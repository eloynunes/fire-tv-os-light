/*-
 * Driver Realtek RTL8153B em userspace (USB Host API), na configuração 1 (interface de fabricante).
 *
 * Derivado do driver BSD ure(4) — FreeBSD sys/dev/usb/net/if_ure.c + if_urereg.h e
 * OpenBSD sys/dev/usb/if_ure.c + if_urereg.h — sob a licença abaixo:
 *
 * Copyright (c) 2015-2016 Kevin Lo <kevlo@FreeBSD.org>  (privacy-check: allow, aviso de licença BSD obrigatório)
 * Copyright (c) 2015, 2016, 2019 Kevin Lo <kevlo@openbsd.org>  (privacy-check: allow, aviso de licença BSD obrigatório)
 * Copyright (c) 2020 Jonathon Fletcher <jonathon.fletcher@gmail.com>  (privacy-check: allow, aviso de licença BSD obrigatório)
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions
 * are met:
 * 1. Redistributions of source code must retain the above copyright
 *    notice, this list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright
 *    notice, this list of conditions and the following disclaimer in the
 *    documentation and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE AUTHOR AND CONTRIBUTORS ``AS IS'' AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED.  IN NO EVENT SHALL THE AUTHOR OR CONTRIBUTORS BE LIABLE
 * FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
 * DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS
 * OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION)
 * HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT
 * LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY
 * OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF
 * SUCH DAMAGE.
 */
package com.firetvoslight.ethernet.usb

import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.SystemClock
import com.firetvoslight.ethernet.usb.Rtl8153Proto as P
import java.io.IOException
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** O adaptador responde, mas o chip não é um RTL8153B: quem chamou pode tentar o modo CDC-ECM. */
class UnsupportedChipException(msg: String) : IOException(msg)

/**
 * Por que existe: no RTL8153 o modo CDC-ECM (configuração 2) não funciona em kernels que têm o
 * r8152 embutido — o kernel volta o adaptador para a configuração 1 logo após o setConfiguration.
 * Na configuração 1 a interface de fabricante fica livre quando o kernel não reconhece o chip
 * (caso do RTL8153B em kernels antigos), e este driver fala com ela direto.
 *
 * Threads: idênticas a [EcmDevice]. open()/close() de qualquer thread; run() ocupa a "thread USB"
 * (único consumidor de requestWait); send() é seguro de qualquer thread (só enfileira).
 * Leituras/escritas de registradores são transferências de controle síncronas feitas em open()
 * e na thread USB (consulta de link); close() faz só escritas de melhor esforço.
 *
 * Link: o estado vem de PLA_PHYSTATUS, consultado a cada [LINK_POLL_MS] e na hora em que chega
 * qualquer pacote do endpoint de interrupção (usado só como "acorde", sem interpretar o conteúdo).
 */
class Rtl8153Device(
    private val usb: UsbManager,
    val device: UsbDevice,
    private val log: (String) -> Unit = {},
) : EcmDeviceApi {

    private class Slot(val kind: Int, val req: UsbRequest, val buf: ByteBuffer)

    private companion object {
        const val K_IN = 0
        const val K_INT = 1
        const val K_OUT = 2
        const val CTRL_TIMEOUT = 1000
        const val RX_BUF = 16384          // dentro do limite clássico do usbfs; RX_EARLY_SIZE acompanha
        const val RX_REQUESTS = 16
        const val TX_SLOTS = 128          // rajadas de ACK do TCP enchem 32 vagas com facilidade
        const val TX_BUF = 2048
        const val MIN_FRAME = 60
        const val MAX_FRAME = 1518 + 4    // com etiqueta VLAN
        const val MTU = 1500
        const val LINK_POLL_MS = 1000L
        const val LINK_POLL_FAST_MS = 250L
        const val CTRL_FAIL_LIMIT = 5
        const val VENDOR_CONFIG = 1
    }

    @Volatile private var conn: UsbDeviceConnection? = null
    private var itf: UsbInterface? = null
    private var inEp: UsbEndpoint? = null
    private var outEp: UsbEndpoint? = null
    private var intEp: UsbEndpoint? = null
    private var outMps = 512
    private var chipVer = 0

    private val closing = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val runStarted = AtomicBoolean(false)
    private val runDone = CountDownLatch(1)

    private val txLock = Any()
    private val txFree = ArrayDeque<Slot>()
    private val txAll = ArrayList<Slot>()
    private val rxAll = ArrayList<Slot>()
    private val txStage = ByteArray(TX_BUF)

    private val rxFrames = AtomicLong(); private val txFrames = AtomicLong()
    private val rxBytes = AtomicLong(); private val txBytes = AtomicLong()
    private val rxErrors = AtomicLong(); private val txErrors = AtomicLong(); private val txDropped = AtomicLong()

    // ------------------------------------------------------------ registradores

    private val rbuf = ByteArray(8)

    private fun c(): UsbDeviceConnection = conn ?: throw IOException("conexão fechada")

    private fun readMem(addr: Int, mcu: Int, out: ByteArray, len: Int) {
        val n = c().controlTransfer(P.REQ_TYPE_READ, P.REQ, addr, mcu, out, len, CTRL_TIMEOUT)
        if (n != len) throw IOException("leitura de registrador 0x%04x/%s falhou (%d)".format(addr, mcuName(mcu), n))
    }

    private fun writeRaw(w: P.RegWrite) {
        val n = c().controlTransfer(P.REQ_TYPE_WRITE, P.REQ, w.addr, w.index, w.data, w.data.size, CTRL_TIMEOUT)
        if (n != w.data.size) throw IOException("escrita de registrador 0x%04x (wIndex 0x%04x) falhou (%d)".format(w.addr, w.index, n))
    }

    private fun mcuName(mcu: Int) = if (mcu and P.MCU_PLA != 0) "PLA" else "USB"

    private fun read4(reg: Int, mcu: Int): Int = synchronized(rbuf) {
        readMem(P.alignedAddr(reg), mcu, rbuf, 4)
        P.le32(rbuf)
    }

    private fun read2(reg: Int, mcu: Int) = P.extract2(reg, read4(P.alignedAddr(reg), mcu))
    private fun read1(reg: Int, mcu: Int) = P.extract1(reg, read4(P.alignedAddr(reg), mcu))
    private fun write1(reg: Int, mcu: Int, v: Int) = writeRaw(P.write1(reg, mcu, v))
    private fun write2(reg: Int, mcu: Int, v: Int) = writeRaw(P.write2(reg, mcu, v))
    private fun write4(reg: Int, mcu: Int, v: Int) = writeRaw(P.write4(reg, mcu, v))

    private fun setBit1(reg: Int, mcu: Int, x: Int) = write1(reg, mcu, read1(reg, mcu) or x)
    private fun clrBit1(reg: Int, mcu: Int, x: Int) = write1(reg, mcu, read1(reg, mcu) and x.inv())
    private fun setBit2(reg: Int, mcu: Int, x: Int) = write2(reg, mcu, read2(reg, mcu) or x)
    private fun clrBit2(reg: Int, mcu: Int, x: Int) = write2(reg, mcu, read2(reg, mcu) and x.inv())
    private fun clrBit4(reg: Int, mcu: Int, x: Int) = write4(reg, mcu, read4(reg, mcu) and x.inv())

    private fun ocpRead(addr: Int): Int {
        write2(P.PLA_OCP_GPHY_BASE, P.MCU_PLA, P.ocpPage(addr))
        return read2(P.ocpWindow(addr), P.MCU_PLA)
    }

    private fun ocpWrite(addr: Int, v: Int) {
        write2(P.PLA_OCP_GPHY_BASE, P.MCU_PLA, P.ocpPage(addr))
        write2(P.ocpWindow(addr), P.MCU_PLA, v)
    }

    private fun waitFor(what: String, tries: Int, sleepMs: Long, cond: () -> Boolean): Boolean {
        for (i in 0 until tries) {
            if (cond()) return true
            if (closing.get()) throw IOException("fechado durante a inicialização")
            Thread.sleep(sleepMs)
        }
        log("ATENÇÃO: tempo esgotado esperando $what")
        return false
    }

    // ------------------------------------------------------------------ open

    override fun open(): EcmInfo {
        if (!usb.hasPermission(device)) throw IOException("Sem permissão USB para ${device.deviceName}")
        val cn = usb.openDevice(device) ?: throw IOException("openDevice falhou para ${device.deviceName}")
        conn = cn
        try {
            return bringUp(cn)
        } catch (e: Exception) {
            log("open falhou: ${e.message}; fechando")
            closing.set(true)
            itf?.let { try { cn.releaseInterface(it) } catch (_: Exception) {} }
            try { releaseRequests() } catch (_: Exception) {}
            try { cn.close() } catch (_: Exception) {}
            conn = null
            throw if (e is IOException) e else IOException("Falha ao abrir RTL8153: ${e.message}", e)
        }
    }

    private fun vendorConfig(): UsbConfiguration? {
        for (i in 0 until device.configurationCount) {
            val cfg = device.getConfiguration(i)
            if (cfg.id != VENDOR_CONFIG) continue
            for (j in 0 until cfg.interfaceCount) {
                val f = cfg.getInterface(j)
                if (f.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC && f.id == 0 && f.alternateSetting == 0) return cfg
            }
        }
        return null
    }

    private fun bringUp(cn: UsbDeviceConnection): EcmInfo {
        val cfg = vendorConfig() ?: throw IOException("configuração $VENDOR_CONFIG sem interface de fabricante")
        var vendor: UsbInterface? = null
        for (j in 0 until cfg.interfaceCount) {
            val f = cfg.getInterface(j)
            if (f.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC && f.id == 0 && f.alternateSetting == 0) vendor = f
        }
        val v = vendor!!
        for (i in 0 until v.endpointCount) {
            val e = v.getEndpoint(i)
            when {
                e.type == UsbConstants.USB_ENDPOINT_XFER_BULK && e.direction == UsbConstants.USB_DIR_IN -> inEp = e
                e.type == UsbConstants.USB_ENDPOINT_XFER_BULK -> outEp = e
                e.type == UsbConstants.USB_ENDPOINT_XFER_INT && e.direction == UsbConstants.USB_DIR_IN -> intEp = e
            }
        }
        val ein = inEp ?: throw IOException("bulk IN ausente na interface de fabricante")
        val eout = outEp ?: throw IOException("bulk OUT ausente na interface de fabricante")
        outMps = eout.maxPacketSize.coerceAtLeast(64)
        log("RTL8153: interface 0 in=0x%02x out=0x%02x int=%s mps=%d".format(
            ein.address, eout.address, intEp?.let { "0x%02x".format(it.address) } ?: "-", eout.maxPacketSize))

        // Configuração ativa: a de fabricante é a que o kernel escolhe; nunca ir para a 2 (ECM).
        val one = ByteArray(1)
        val r = cn.controlTransfer(0x80, 0x08, 0, 0, one, 1, CTRL_TIMEOUT)
        val active = if (r == 1) one[0].toInt() and 0xFF else -1
        log("configuração ativa=$active")
        if (active != VENDOR_CONFIG) {
            log("setConfiguration($VENDOR_CONFIG)")
            if (!cn.setConfiguration(cfg)) throw IOException("setConfiguration($VENDOR_CONFIG) falhou")
        }
        claim(cn, v)
        itf = v

        // Sondagem só de leitura: versão do chip e MAC.
        chipVer = read2(P.PLA_TCR1, P.MCU_PLA) and P.VERSION_MASK
        val name = P.chipName(chipVer) ?: "desconhecido"
        log("chip: $name (versão 0x%04x)".format(chipVer))
        if (!P.isSupported(chipVer)) throw UnsupportedChipException("chip $name (0x%04x) não suportado por este driver".format(chipVer))

        initChip()
        val mac = readMac()
        nicReset()
        startMac(mac)
        startPhy()

        for (i in 0 until TX_SLOTS) {
            val rq = UsbRequest()
            if (!rq.initialize(cn, eout)) throw IOException("UsbRequest.initialize(OUT) falhou")
            val s = Slot(K_OUT, rq, ByteBuffer.allocateDirect(TX_BUF))
            rq.clientData = s
            txAll += s; txFree.add(s)
        }
        return EcmInfo(
            mac = mac, maxSegmentSize = 1514, configuration = VENDOR_CONFIG,
            deviceName = device.deviceName, product = device.productName ?: "USB Ethernet",
            hasNotifications = true, // link vem do registrador PLA_PHYSTATUS
        )
    }

    private fun claim(cn: UsbDeviceConnection, f: UsbInterface) {
        val deadline = SystemClock.elapsedRealtime() + 2000
        var tries = 0
        while (true) {
            tries++
            if (cn.claimInterface(f, false)) {
                if (tries > 1) log("interface 0 liberada após $tries tentativas")
                return
            }
            if (SystemClock.elapsedRealtime() >= deadline) break
            Thread.sleep(100)
        }
        log("ATENÇÃO: interface 0 ocupada; forçando e desligando o driver do kernel.")
        if (!cn.claimInterface(f, true)) throw IOException("claimInterface(0) falhou mesmo forçando")
    }

    private fun readMac(): ByteArray {
        val b = ByteArray(8)
        readMem(P.PLA_BACKUP, P.MCU_PLA, b, 8)
        var m = b.copyOf(6)
        if (m.all { it == 0.toByte() } || m[0].toInt() and 1 != 0) {
            readMem(P.PLA_IDR, P.MCU_PLA, b, 8)
            m = b.copyOf(6)
        }
        if (m.all { it == 0.toByte() } || m.all { it == 0xFF.toByte() } || m[0].toInt() and 1 != 0) {
            val seed = try { conn?.serial } catch (_: Exception) { null } ?: device.deviceName
            m = EcmDescriptors.fallbackMac("${device.vendorId}:${device.productId}:$seed")
            log("MAC do chip inválido; usando MAC local derivado do serial")
        } else log("MAC do chip: ${fmt(m)}")
        return m
    }

    private fun fmt(m: ByteArray) = m.joinToString(":") { "%02x".format(it) }

    /** Inicialização do RTL8153B (equivalente ao rtl8153b_init do ure(4)). */
    private fun initChip() {
        clrBit2(P.USB_LPM_CONFIG, P.MCU_USB, P.LPM_U1U2_EN)

        waitFor("autoload do chip", 500, 20) {
            read2(P.PLA_BOOT_CTRL, P.MCU_PLA) and P.AUTOLOAD_DONE != 0
        }
        var st = 0
        waitFor("PHY estabilizar", 500, 20) {
            st = ocpRead(P.OCP_PHY_STATUS) and P.PHY_STAT_MASK
            st == P.PHY_STAT_LAN_ON || st == P.PHY_STAT_PWRDN || st == P.PHY_STAT_EXT_INIT
        }
        // Liga o PHY se estiver desligado (BMCR power-down).
        val bmcr = ocpRead(P.OCP_BASE_MII + P.MII_BMCR * 2)
        if (bmcr and P.BMCR_PDOWN != 0) {
            log("PHY desligado; ligando")
            ocpWrite(P.OCP_BASE_MII + P.MII_BMCR * 2, bmcr and P.BMCR_PDOWN.inv())
        }
        waitFor("PHY em LAN_ON", 500, 20) {
            st = ocpRead(P.OCP_PHY_STATUS) and P.PHY_STAT_MASK
            st == P.PHY_STAT_LAN_ON
        }

        clrBit2(P.USB_U2P3_CTRL, P.MCU_USB, P.U2P3_ENABLE)
        write2(P.USB_MSC_TIMER, P.MCU_USB, 4095)              // 32760 ms
        clrBit2(P.USB_POWER_CUT, P.MCU_USB, P.PWR_EN)
        clrBit2(P.USB_MISC_0, P.MCU_USB, P.PCUT_STATUS)
        clrBit1(P.USB_POWER_CUT, P.MCU_USB, P.UPS_EN or P.USP_PREWAKE)
        clrBit1(P.USB_MISC_2, P.MCU_USB, P.UPS_FORCE_PWR_DOWN or P.UPS_NO_UPS)
        clrBit1(P.PLA_INDICATE_FALG, P.MCU_PLA, P.UPCOMING_RUNTIME_D3)
        clrBit1(P.PLA_SUSPEND_FLAG, P.MCU_PLA, P.LINK_CHG_EVENT)
        clrBit2(P.PLA_EXTRA_STATUS, P.MCU_PLA, P.LINK_CHANGE_FLAG)

        write1(P.PLA_CRWECR, P.MCU_PLA, P.CRWECR_CONFIG)
        clrBit2(P.PLA_CONFIG34, P.MCU_PLA, P.LINK_OFF_WAKE_EN)
        write1(P.PLA_CRWECR, P.MCU_PLA, P.CRWECR_NORMAL)

        var reg = read2(P.PLA_EXTRA_STATUS, P.MCU_PLA)
        reg = if (P.linkUp(read2(P.PLA_PHYSTATUS, P.MCU_PLA))) reg or P.CUR_LINK_OK else reg and P.CUR_LINK_OK.inv()
        write2(P.PLA_EXTRA_STATUS, P.MCU_PLA, reg or P.POLL_LINK_CHG)

        setBit2(P.PLA_MAC_PWR_CTRL2, P.MCU_PLA, P.MAC_CLK_SPDWN_EN)
        // Agregação de RX ligada.
        clrBit2(P.USB_USB_CTRL, P.MCU_USB, P.RX_AGG_DISABLE or P.RX_ZERO_EN)
        setBit2(P.PLA_RSTTALLY, P.MCU_PLA, P.TALLY_RESET)
    }

    private fun macReset() {
        write1(P.PLA_CR, P.MCU_PLA, P.CR_RST)
        waitFor("reset do MAC", 1000, 1) { read1(P.PLA_CR, P.MCU_PLA) and P.CR_RST == 0 }
    }

    private fun aldps(enable: Boolean) {
        val reg = ocpRead(P.OCP_POWER_CFG)
        if (enable) { ocpWrite(P.OCP_POWER_CFG, reg or P.EN_ALDPS); return }
        ocpWrite(P.OCP_POWER_CFG, reg and P.EN_ALDPS.inv())
        for (i in 0 until 20) {
            Thread.sleep(1)
            if (read2(0xe000, P.MCU_PLA) and 0x0100 != 0) break
        }
    }

    /** Equivalente ao rtl8153_nic_reset do ure(4), ramo RTL8153B. */
    private fun nicReset() {
        clrBit2(P.USB_LPM_CONFIG, P.MCU_USB, P.LPM_U1U2_EN)
        clrBit2(P.USB_U2P3_CTRL, P.MCU_USB, P.U2P3_ENABLE)
        aldps(false)

        setBit2(P.PLA_MISC_1, P.MCU_PLA, P.RXDY_GATED_EN)
        // Desliga teredo/WoL.
        write1(P.PLA_TEREDO_CFG, P.MCU_PLA, 0xff)
        write2(P.PLA_WDT6_CTRL, P.MCU_PLA, P.WDT6_SET_MODE)
        write2(P.PLA_REALWOW_TIMER, P.MCU_PLA, 0)
        write4(P.PLA_TEREDO_TIMER, P.MCU_PLA, 0)

        clrBit4(P.PLA_RCR, P.MCU_PLA, P.RCR_ACPT_ALL)
        macReset()
        // Reset da BMU (endpoints IN/OUT).
        var b = read1(P.USB_BMU_RESET, P.MCU_USB)
        b = b and (P.BMU_RESET_EP_IN or P.BMU_RESET_EP_OUT).inv()
        write1(P.USB_BMU_RESET, P.MCU_USB, b)
        write1(P.USB_BMU_RESET, P.MCU_USB, b or P.BMU_RESET_EP_IN or P.BMU_RESET_EP_OUT)

        clrBit1(P.PLA_OOB_CTRL, P.MCU_PLA, P.NOW_IS_OOB)
        clrBit2(P.PLA_SFF_STS_7, P.MCU_PLA, P.MCU_BORW_EN)
        if (!waitFor("lista de links (OOB)", 1000, 1) { read1(P.PLA_OOB_CTRL, P.MCU_PLA) and P.LINK_LIST_READY != 0 })
            throw IOException("tempo esgotado esperando OOB")
        setBit2(P.PLA_SFF_STS_7, P.MCU_PLA, P.RE_INIT_LL)
        if (!waitFor("lista de links (OOB) após RE_INIT_LL", 1000, 1) { read1(P.PLA_OOB_CTRL, P.MCU_PLA) and P.LINK_LIST_READY != 0 })
            throw IOException("tempo esgotado esperando OOB")

        clrBit2(P.PLA_CPCR, P.MCU_PLA, P.CPCR_RX_VLAN)       // sem retirada de VLAN por hardware
        write2(P.PLA_RMS, P.MCU_PLA, P.frameLen(MTU))
        write1(P.PLA_MTPS, P.MCU_PLA, P.MTPS_JUMBO)

        setBit2(P.PLA_TCR0, P.MCU_PLA, P.TCR0_AUTO_FIFO)
        macReset()
        write4(P.PLA_RXFIFO_CTRL0, P.MCU_PLA, P.RXFIFO_THR1_NORMAL)
        write2(P.PLA_RXFIFO_CTRL1, P.MCU_PLA, P.RXFIFO_THR2_NORMAL)
        write2(P.PLA_RXFIFO_CTRL2, P.MCU_PLA, P.RXFIFO_THR3_NORMAL)
        write4(P.PLA_TXFIFO_CTRL, P.MCU_PLA, P.TXFIFO_THR_NORMAL2)
        write4(P.USB_RX_BUF_TH, P.MCU_USB, P.RX_THR_B)
        clrBit2(P.PLA_MAC_PWR_CTRL3, P.MCU_PLA, P.PLA_MCU_SPDWN_EN)

        aldps(true)
    }

    /** MAC, agregação de RX, filtro e liga RX/TX (equivalente a ifmedia_init + iff do ure(4)). */
    private fun startMac(mac: ByteArray) {
        write1(P.PLA_CRWECR, P.MCU_PLA, P.CRWECR_CONFIG)
        val m8 = mac.copyOf(8)
        val n = c().controlTransfer(P.REQ_TYPE_WRITE, P.REQ, P.PLA_IDR, P.MCU_PLA or P.BYTE_EN_SIX_BYTES, m8, 8, CTRL_TIMEOUT)
        write1(P.PLA_CRWECR, P.MCU_PLA, P.CRWECR_NORMAL)
        if (n != 8) throw IOException("escrita do MAC falhou ($n)")

        write2(P.USB_RX_EARLY_SIZE, P.MCU_USB, P.rxEarlySize(RX_BUF, MTU))
        write2(P.USB_RX_EARLY_AGG, P.MCU_USB, 158)
        write2(P.USB_RX_EXTRA_AGG_TMR, P.MCU_USB, 1875)
        // USB 2.0 (high speed): ajuste de L1 como no ure(4).
        var l1 = read2(P.USB_L1_CTRL, P.MCU_USB)
        l1 = (l1 and 0x0f.inv()) or 0x01
        write2(P.USB_L1_CTRL, P.MCU_USB, l1)
        if (chipVer == 0x6010) {
            clrBit2(P.USB_FW_TASK, P.MCU_USB, P.FC_PATCH_TASK)
            Thread.sleep(1)
            setBit2(P.USB_FW_TASK, P.MCU_USB, P.FC_PATCH_TASK)
        }

        // Reinicia o filtro de pacotes.
        clrBit2(P.PLA_FMC, P.MCU_PLA, P.FMC_FCR_MCU_EN)
        setBit2(P.PLA_FMC, P.MCU_PLA, P.FMC_FCR_MCU_EN)

        setBit1(P.PLA_CR, P.MCU_PLA, P.CR_RE or P.CR_TE)
        write1(P.USB_UPT_RXDMA_OWN, P.MCU_USB, P.OWN_UPDATE or P.OWN_CLEAR)
        clrBit2(P.PLA_MISC_1, P.MCU_PLA, P.RXDY_GATED_EN)

        // Filtro: nosso MAC + broadcast + todo multicast (IPv6 precisa de NDP/RA em multicast).
        write4(P.PLA_MAR, P.MCU_PLA, -1)
        write4(P.PLA_MAR + 4, P.MCU_PLA, -1)
        var rcr = read4(P.PLA_RCR, P.MCU_PLA) and P.RCR_ACPT_ALL.inv()
        rcr = rcr or P.RCR_APM or P.RCR_AB or P.RCR_AM
        write4(P.PLA_RCR, P.MCU_PLA, rcr)
        log("MAC ligado: RCR=0x%08x".format(read4(P.PLA_RCR, P.MCU_PLA)))
    }

    /** Anuncia 10/100/1000 com pausa e (re)inicia a autonegociação se preciso. */
    private fun startPhy() {
        val anar = P.ANAR_CSMA or P.ANAR_10 or P.ANAR_10_FD or P.ANAR_TX or P.ANAR_TX_FD or P.ANAR_FC or P.ANAR_PAUSE_ASYM
        val gtcr = P.GTCR_ADV_1000TFDX or P.GTCR_ADV_1000THDX
        val oldAnar = ocpRead(P.OCP_BASE_MII + P.MII_ANAR * 2)
        val oldGtcr = ocpRead(P.OCP_BASE_MII + P.MII_GTCR * 2)
        val bmcr = ocpRead(P.OCP_BASE_MII + P.MII_BMCR * 2)
        val phy = read2(P.PLA_PHYSTATUS, P.MCU_PLA)
        // Basta já anunciar 10/100/1000 full-duplex; reiniciar a negociação derruba o link por ~3 s.
        val need = P.ANAR_10_FD or P.ANAR_TX or P.ANAR_TX_FD
        val same = oldAnar and need == need && oldGtcr and P.GTCR_ADV_1000TFDX != 0
        if (same && bmcr and P.BMCR_AUTOEN != 0 && bmcr and P.BMCR_PDOWN == 0) {
            log("PHY já em autonegociação (BMCR=0x%04x PHYSTATUS=0x%04x)".format(bmcr, phy))
            return
        }
        ocpWrite(P.OCP_BASE_MII + P.MII_ANAR * 2, anar)
        ocpWrite(P.OCP_BASE_MII + P.MII_GTCR * 2, gtcr)
        ocpWrite(P.OCP_BASE_MII + P.MII_BMCR * 2, P.BMCR_AUTOEN or P.BMCR_STARTNEG)
        log("autonegociação reiniciada (BMCR antes=0x%04x ANAR antes=0x%04x GTCR antes=0x%04x)".format(bmcr, oldAnar, oldGtcr))
    }

    // ------------------------------------------------------------------- run

    private var linkUp = false
    private var linkKnown = false
    private var linkBps = 0L
    private var ctrlFails = 0

    /** Lê PLA_PHYSTATUS e avisa mudanças. Falhas seguidas = adaptador removido. */
    private fun pollLink(link: LinkListener) {
        val st = try {
            read2(P.PLA_PHYSTATUS, P.MCU_PLA).also { ctrlFails = 0 }
        } catch (e: IOException) {
            if (closing.get()) return
            if (++ctrlFails >= CTRL_FAIL_LIMIT) throw IOException("registradores inacessíveis (adaptador removido?): ${e.message}", e)
            return
        }
        val up = P.linkUp(st)
        val bps = if (up) P.linkSpeed(st) else 0L
        if (linkKnown && up == linkUp && bps == linkBps) return
        if (up && !linkUp) {
            // Ao subir o link, garante RX/TX ligados (como o ure(4)).
            try { setBit1(P.PLA_CR, P.MCU_PLA, P.CR_RE or P.CR_TE) } catch (_: IOException) {}
        }
        linkKnown = true; linkUp = up; linkBps = bps
        log("link ${if (up) "ativo" else "inativo"} ${bps / 1_000_000} Mb/s %s (PHYSTATUS=0x%04x)".format(
            if (st and P.PHYSTATUS_FDX != 0) "full-duplex" else "half-duplex", st))
        link.onLink(up, bps, bps)
    }

    override fun run(frames: FrameListener, link: LinkListener, tickMs: () -> Long, onTick: () -> Unit) {
        val cn = conn ?: throw IllegalStateException("open() não foi chamado")
        val ein = inEp!!
        if (closing.get()) return
        runStarted.set(true)
        try {
            val rx = ByteArray(RX_BUF)
            for (i in 0 until RX_REQUESTS) {
                val s = newSlot(cn, K_IN, ein, RX_BUF)
                rxAll += s
                if (!s.req.queue(s.buf)) throw IOException("queue(IN) falhou")
            }
            val ie = intEp
            if (ie != null) {
                val s = newSlot(cn, K_INT, ie, ie.maxPacketSize.coerceIn(8, 64))
                rxAll += s
                if (!s.req.queue(s.buf)) throw IOException("queue(INT) falhou")
            }
            val sink = P.FrameSink { off, len ->
                rxFrames.incrementAndGet(); rxBytes.addAndGet(len.toLong())
                frames.onFrame(rx, off, len)
            }

            pollLink(link)
            var lastTick = System.nanoTime()
            var lastPoll = lastTick
            var zeroRun = 0
            while (!closing.get()) {
                val now = System.nanoTime()
                val tick = tickMs().coerceIn(50L, 30000L)
                val pollEvery = if (linkUp) LINK_POLL_MS else LINK_POLL_FAST_MS
                val wait = minOf(
                    tick - (now - lastTick) / 1_000_000,
                    pollEvery - (now - lastPoll) / 1_000_000,
                ).coerceIn(10L, 30000L)

                var req: UsbRequest? = null
                try {
                    req = cn.requestWait(wait)
                } catch (_: TimeoutException) {
                    // sem atividade
                } catch (e: Exception) {
                    if (closing.get()) break
                    throw IOException("requestWait falhou: adaptador removido? ${e.message}", e)
                }
                if (closing.get()) break

                var pollNow = false
                if (req != null) {
                    val s = req.clientData as? Slot
                    when (s?.kind) {
                        K_IN -> {
                            val pos = s.buf.position()
                            if (pos in 1..rx.size) {
                                s.buf.flip(); s.buf.get(rx, 0, pos)
                                zeroRun = 0
                                val r = P.parseRx(rx, pos, sink)
                                if (r.errors > 0) rxErrors.addAndGet(r.errors.toLong())
                            } else if (pos == 0) {
                                if (++zeroRun > 2000) throw IOException("transferências IN falhando em sequência (adaptador removido?)")
                            } else rxErrors.incrementAndGet()
                            s.buf.clear()
                            if (!s.req.queue(s.buf)) {
                                if (closing.get()) break
                                throw IOException("re-queue(IN) falhou")
                            }
                        }
                        K_INT -> {
                            if (s.buf.position() > 0) pollNow = true
                            s.buf.clear()
                            if (!s.req.queue(s.buf)) {
                                if (closing.get()) break
                                throw IOException("re-queue(INT) falhou")
                            }
                        }
                        K_OUT -> synchronized(txLock) { txFree.add(s) }
                        else -> log("requisição desconhecida ignorada")
                    }
                } else if (closing.get()) break

                val t = System.nanoTime()
                if (pollNow || (t - lastPoll) / 1_000_000 >= pollEvery) {
                    lastPoll = t
                    pollLink(link)
                }
                if ((t - lastTick) / 1_000_000 >= tick) { lastTick = t; onTick() }
            }
        } finally {
            runDone.countDown()
            releaseRequests()
        }
    }

    private fun newSlot(cn: UsbDeviceConnection, kind: Int, ep: UsbEndpoint, size: Int): Slot {
        val rq = UsbRequest()
        if (!rq.initialize(cn, ep)) throw IOException("UsbRequest.initialize falhou (ep 0x%02x)".format(ep.address))
        val s = Slot(kind, rq, ByteBuffer.allocateDirect(size))
        rq.clientData = s
        return s
    }

    // ------------------------------------------------------------------ send

    override fun send(frame: ByteArray, off: Int, len: Int): Boolean {
        if (closing.get() || conn == null) return false
        if (len <= 0 || off < 0 || off + len > frame.size || len > MAX_FRAME) { txErrors.incrementAndGet(); return false }
        val padded = maxOf(len, MIN_FRAME)
        val total = P.TX_DESC_LEN + padded
        val needZlp = total % outMps == 0
        synchronized(txLock) {
            if (txFree.size < (if (needZlp) 2 else 1)) { txDropped.incrementAndGet(); return false }
            val s = txFree.poll()!!
            P.putTxDesc(txStage, 0, padded)
            System.arraycopy(frame, off, txStage, P.TX_DESC_LEN, len)
            java.util.Arrays.fill(txStage, P.TX_DESC_LEN + len, total, 0)
            val b = s.buf
            b.clear()
            b.put(txStage, 0, total)
            b.flip()
            if (!s.req.queue(b)) {
                txFree.add(s); txErrors.incrementAndGet(); return false
            }
            if (needZlp) {
                val z = txFree.poll()!!
                z.buf.clear(); z.buf.limit(0)
                if (!z.req.queue(z.buf)) { txFree.add(z); txErrors.incrementAndGet() }
            }
        }
        txFrames.incrementAndGet(); txBytes.addAndGet(padded.toLong())
        return true
    }

    override fun stats() = EcmStats(
        rxFrames.get(), txFrames.get(), rxBytes.get(), txBytes.get(),
        rxErrors.get(), txErrors.get(), txDropped.get(),
    )

    // ----------------------------------------------------------------- close

    override fun close() {
        if (!closing.compareAndSet(false, true)) return
        val cn = conn ?: return
        try {
            synchronized(txLock) { txAll.forEach { try { it.req.cancel() } catch (_: Exception) {} } }
            rxAll.toList().forEach { try { it.req.cancel() } catch (_: Exception) {} }
            // Melhor esforço: para de aceitar quadros e desliga RX/TX (falha em silêncio se o adaptador sumiu).
            try {
                val w = P.write1(P.PLA_CR, P.MCU_PLA, 0)
                cn.controlTransfer(P.REQ_TYPE_WRITE, P.REQ, w.addr, w.index, w.data, 4, 300)
            } catch (_: Exception) {}
            if (runStarted.get()) runDone.await(1500, TimeUnit.MILLISECONDS)
            itf?.let { try { cn.releaseInterface(it) } catch (_: Exception) {} }
            if (!runStarted.get() || runDone.count == 0L) releaseRequests()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            try { cn.close() } catch (_: Exception) {}
            conn = null
        }
    }

    private fun releaseRequests() {
        if (!released.compareAndSet(false, true)) return
        synchronized(txLock) { txAll.forEach { try { it.req.close() } catch (_: Exception) {} } }
        rxAll.toList().forEach { try { it.req.close() } catch (_: Exception) {} }
    }
}
