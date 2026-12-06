/*-
 * Partes puras (sem tipos Android) do driver Realtek RTL8153B em userspace: endereços de
 * registradores, empacotamento das leituras/escritas de controle, descritores de TX e o
 * percurso dos agregados de RX.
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

object Rtl8153Proto {
    // ---- requisições de controle (vendor, bRequest 0x05; wIndex = tipo de MCU | byte-enable)
    const val REQ_TYPE_READ = 0xC0
    const val REQ_TYPE_WRITE = 0x40
    const val REQ = 0x05

    const val MCU_PLA = 0x0100
    const val MCU_USB = 0x0000

    const val BYTE_EN_DWORD = 0xff
    const val BYTE_EN_WORD = 0x33
    const val BYTE_EN_BYTE = 0x11
    const val BYTE_EN_SIX_BYTES = 0x3f

    // ---- registradores PLA
    const val PLA_IDR = 0xc000
    const val PLA_RCR = 0xc010
    const val PLA_RMS = 0xc016
    const val PLA_RXFIFO_CTRL0 = 0xc0a0
    const val PLA_RXFIFO_CTRL1 = 0xc0a4
    const val PLA_RXFIFO_CTRL2 = 0xc0a8
    const val PLA_FMC = 0xc0b4
    const val PLA_TEREDO_CFG = 0xc0bc
    const val PLA_MAR = 0xcd00
    const val PLA_BACKUP = 0xd000
    const val PLA_TEREDO_TIMER = 0xd2cc
    const val PLA_REALWOW_TIMER = 0xd2e8
    const val PLA_SUSPEND_FLAG = 0xd38a
    const val PLA_INDICATE_FALG = 0xd38c
    const val PLA_EXTRA_STATUS = 0xd398
    const val PLA_BOOT_CTRL = 0xe004
    const val PLA_MAC_PWR_CTRL2 = 0xe0ca
    const val PLA_MAC_PWR_CTRL3 = 0xe0cc
    const val PLA_WDT6_CTRL = 0xe428
    const val PLA_TCR0 = 0xe610
    const val PLA_TCR1 = 0xe612
    const val PLA_MTPS = 0xe615
    const val PLA_TXFIFO_CTRL = 0xe618
    const val PLA_RSTTALLY = 0xe800
    const val PLA_CR = 0xe813
    const val PLA_CRWECR = 0xe81c
    const val PLA_CONFIG34 = 0xe820
    const val PLA_OOB_CTRL = 0xe84f
    const val PLA_CPCR = 0xe854
    const val PLA_MISC_1 = 0xe85a
    const val PLA_OCP_GPHY_BASE = 0xe86c
    const val PLA_SFF_STS_7 = 0xe8de
    const val PLA_PHYSTATUS = 0xe908

    // ---- registradores USB
    const val USB_L1_CTRL = 0xb45e
    const val USB_U2P3_CTRL = 0xb460
    const val USB_MSC_TIMER = 0xcbfc
    const val USB_LPM_CONFIG = 0xcfd8
    const val USB_MISC_2 = 0xcfff
    const val USB_FW_TASK = 0xd4e8
    const val USB_USB_CTRL = 0xd406
    const val USB_RX_BUF_TH = 0xd40c
    const val USB_RX_EARLY_AGG = 0xd42c
    const val USB_RX_EARLY_SIZE = 0xd42e
    const val USB_RX_EXTRA_AGG_TMR = 0xd432
    const val USB_UPT_RXDMA_OWN = 0xd437
    const val USB_BMU_RESET = 0xd4b0
    const val USB_POWER_CUT = 0xd80a
    const val USB_MISC_0 = 0xd81a

    // ---- registradores do PHY (acesso OCP)
    const val OCP_BASE_MII = 0xa400
    const val OCP_PHY_STATUS = 0xa420
    const val OCP_POWER_CFG = 0xa430

    // ---- bits
    const val RCR_AAP = 0x01
    const val RCR_APM = 0x02
    const val RCR_AM = 0x04
    const val RCR_AB = 0x08
    const val RCR_ACPT_ALL = RCR_AAP or RCR_APM or RCR_AM or RCR_AB
    const val RXFIFO_THR1_NORMAL = 0x00080002
    const val RXFIFO_THR2_NORMAL = 0x00a0
    const val RXFIFO_THR3_NORMAL = 0x0110
    const val TXFIFO_THR_NORMAL2 = 0x01000008
    const val FMC_FCR_MCU_EN = 0x0001
    const val WDT6_SET_MODE = 0x0010
    const val TCR0_AUTO_FIFO = 0x0080
    const val VERSION_MASK = 0x7cf0
    const val MTPS_JUMBO = 192
    const val TALLY_RESET = 0x0001
    const val CR_RST = 0x10
    const val CR_RE = 0x08
    const val CR_TE = 0x04
    const val CRWECR_NORMAL = 0x00
    const val CRWECR_CONFIG = 0xc0
    const val NOW_IS_OOB = 0x80
    const val LINK_LIST_READY = 0x02
    const val RXDY_GATED_EN = 0x0008
    const val RE_INIT_LL = 0x8000
    const val MCU_BORW_EN = 0x4000
    const val CPCR_RX_VLAN = 0x0040
    const val LINK_OFF_WAKE_EN = 0x0008
    const val MAC_CLK_SPDWN_EN = 0x8000
    const val PLA_MCU_SPDWN_EN = 0x4000
    const val AUTOLOAD_DONE = 0x0002
    const val LINK_CHG_EVENT = 0x01
    const val UPCOMING_RUNTIME_D3 = 0x01
    const val POLL_LINK_CHG = 0x0001
    const val LINK_CHANGE_FLAG = 0x0100
    const val CUR_LINK_OK = 0x8000
    const val PHYSTATUS_FDX = 0x0001
    const val PHYSTATUS_LINK = 0x0002
    const val PHYSTATUS_10MBPS = 0x0004
    const val PHYSTATUS_100MBPS = 0x0008
    const val PHYSTATUS_1000MBPS = 0x0010
    const val LPM_U1U2_EN = 0x0001
    const val RX_THR_B = 0x00010001
    const val BMU_RESET_EP_IN = 0x01
    const val BMU_RESET_EP_OUT = 0x02
    const val OWN_UPDATE = 0x01
    const val OWN_CLEAR = 0x02
    const val FC_PATCH_TASK = 0x0001
    const val RX_AGG_DISABLE = 0x0010
    const val RX_ZERO_EN = 0x0080
    const val U2P3_ENABLE = 0x0001
    const val PWR_EN = 0x0001
    const val UPS_EN = 0x0010
    const val USP_PREWAKE = 0x0020
    const val UPS_FORCE_PWR_DOWN = 0x01
    const val UPS_NO_UPS = 0x80
    const val PCUT_STATUS = 0x0001
    const val PHY_STAT_MASK = 0x0007
    const val PHY_STAT_EXT_INIT = 2
    const val PHY_STAT_LAN_ON = 3
    const val PHY_STAT_PWRDN = 5
    const val EN_ALDPS = 0x0004

    // ---- registradores MII padrão (IEEE 802.3, cláusula 22)
    const val MII_BMCR = 0
    const val MII_ANAR = 4
    const val MII_GTCR = 9
    const val BMCR_AUTOEN = 0x1000
    const val BMCR_PDOWN = 0x0800
    const val BMCR_STARTNEG = 0x0200
    const val ANAR_CSMA = 0x0001
    const val ANAR_10 = 0x0020
    const val ANAR_10_FD = 0x0040
    const val ANAR_TX = 0x0080
    const val ANAR_TX_FD = 0x0100
    const val ANAR_FC = 0x0400
    const val ANAR_PAUSE_ASYM = 0x0800
    const val GTCR_ADV_1000THDX = 0x0100
    const val GTCR_ADV_1000TFDX = 0x0200

    // ---- descritores de RX/TX
    const val RX_DESC_LEN = 24
    const val RX_ALIGN = 8
    const val RX_LEN_MASK = 0x7fff
    const val TX_DESC_LEN = 8
    const val TX_FS = 1 shl 31
    const val TX_LS = 1 shl 30
    const val TX_LEN_MASK = 0xffff
    const val ETHER_HDR_LEN = 14
    const val ETHER_CRC_LEN = 4
    const val ETHER_VLAN_ENCAP_LEN = 4

    /** Tamanho máximo de quadro aceito pelo chip (RMS) para um MTU, como no ure(4). */
    fun frameLen(mtu: Int) = mtu + ETHER_HDR_LEN + ETHER_CRC_LEN + ETHER_VLAN_ENCAP_LEN

    /** Valor de USB_RX_EARLY_SIZE (unidades de 8 bytes) para um buffer de RX de [rxBuf] bytes. */
    fun rxEarlySize(rxBuf: Int, mtu: Int = 1500) = (rxBuf - (frameLen(mtu) + RX_DESC_LEN + RX_ALIGN)) / 8

    // ------------------------------------------------------------------ registradores

    /** Uma transferência de controle de 4 bytes: endereço alinhado, wIndex (MCU | byte-enable) e dados LE. */
    class RegWrite(val addr: Int, val index: Int, val data: ByteArray)

    fun le32(b: ByteArray, off: Int = 0): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)

    fun putLe32(b: ByteArray, off: Int, v: Int) {
        b[off] = v.toByte(); b[off + 1] = (v ushr 8).toByte()
        b[off + 2] = (v ushr 16).toByte(); b[off + 3] = (v ushr 24).toByte()
    }

    /** Leituras são sempre de 4 bytes alinhados; devolve o endereço alinhado a pedir. */
    fun alignedAddr(reg: Int) = reg and 3.inv()

    /** Extrai 1 byte do dword lido em [alignedAddr]. */
    fun extract1(reg: Int, dword: Int) = (dword ushr ((reg and 3) shl 3)) and 0xff

    /** Extrai 2 bytes do dword lido (o ure(4) só usa endereços pares para 16 bits). */
    fun extract2(reg: Int, dword: Int) = (dword ushr ((reg and 2) shl 3)) and 0xffff

    fun write1(reg: Int, mcu: Int, value: Int): RegWrite {
        val shift = reg and 3
        val d = ByteArray(4)
        putLe32(d, 0, (value and 0xff) shl (shift shl 3))
        return RegWrite(reg and 3.inv(), mcu or (BYTE_EN_BYTE shl shift), d)
    }

    fun write2(reg: Int, mcu: Int, value: Int): RegWrite {
        val shift = reg and 2
        val d = ByteArray(4)
        putLe32(d, 0, (value and 0xffff) shl (shift shl 3))
        return RegWrite(reg and 3.inv(), mcu or (BYTE_EN_WORD shl shift), d)
    }

    fun write4(reg: Int, mcu: Int, value: Int): RegWrite {
        val d = ByteArray(4)
        putLe32(d, 0, value)
        return RegWrite(reg, mcu or BYTE_EN_DWORD, d)
    }

    /** Acesso ao PHY: seleciona a página (addr & 0xf000) em PLA_OCP_GPHY_BASE e usa a janela 0xb000. */
    fun ocpPage(addr: Int) = addr and 0xf000
    fun ocpWindow(addr: Int) = (addr and 0x0fff) or 0xb000

    // ------------------------------------------------------------------ versões

    /** Nome do chip pela versão de PLA_TCR1 (já mascarada); null se o driver não conhece. */
    fun chipName(ver: Int): String? = when (ver) {
        0x4c00, 0x4c10 -> "RTL8152"
        0x5c00, 0x5c10, 0x5c20, 0x5c30 -> "RTL8153"
        0x6000, 0x6010 -> "RTL8153B"
        0x7020, 0x7030 -> "RTL8156"
        0x7410 -> "RTL8156B"
        0x7420 -> "RTL8153D"
        else -> null
    }

    /** Este driver implementa só a sequência de inicialização do RTL8153B. */
    fun isSupported(ver: Int) = ver == 0x6000 || ver == 0x6010

    // ------------------------------------------------------------------ link

    /** Velocidade (bit/s) do link a partir de PLA_PHYSTATUS; 0 se desconhecida. */
    fun linkSpeed(phyStatus: Int): Long = when {
        phyStatus and PHYSTATUS_1000MBPS != 0 -> 1_000_000_000L
        phyStatus and PHYSTATUS_100MBPS != 0 -> 100_000_000L
        phyStatus and PHYSTATUS_10MBPS != 0 -> 10_000_000L
        else -> 0L
    }

    fun linkUp(phyStatus: Int) = phyStatus and PHYSTATUS_LINK != 0

    // ------------------------------------------------------------------ TX

    /** Escreve o descritor de TX (8 bytes) para um quadro único de [len] bytes. */
    fun putTxDesc(dst: ByteArray, off: Int, len: Int) {
        require(len in 1..TX_LEN_MASK) { "tamanho de quadro inválido: $len" }
        putLe32(dst, off, (len and TX_LEN_MASK) or TX_FS or TX_LS)
        putLe32(dst, off + 4, 0) // sem checksum por hardware nem VLAN
    }

    // ------------------------------------------------------------------ RX

    fun interface FrameSink { fun onFrame(off: Int, len: Int) }

    class RxResult(val frames: Int, val errors: Int, val dropped: Int)

    private fun roundUp(v: Int, a: Int) = (v + a - 1) / a * a

    /**
     * Percorre um agregado de RX: [descritor de 24 bytes][quadro + CRC] alinhado a 8, repetido.
     * Entrega cada quadro sem o CRC. Descritor truncado, comprimento absurdo ou maior que o
     * restante descartam o resto do agregado (não há como achar o próximo registro com segurança).
     */
    fun parseRx(buf: ByteArray, len: Int, sink: FrameSink): RxResult {
        var off = 0
        var left = minOf(len, buf.size)
        var frames = 0; var errors = 0; var dropped = 0
        while (left > 0) {
            if (left < RX_DESC_LEN) { errors++; break }
            val pktLen = le32(buf, off) and RX_LEN_MASK
            off += RX_DESC_LEN; left -= RX_DESC_LEN
            if (pktLen >= RX_LEN_MASK || pktLen > left) { errors++; break }
            if (pktLen >= ETHER_HDR_LEN + ETHER_CRC_LEN) {
                sink.onFrame(off, pktLen - ETHER_CRC_LEN); frames++
            } else dropped++
            val adv = roundUp(pktLen, RX_ALIGN)
            off += adv; left -= adv
        }
        return RxResult(frames, errors, dropped)
    }
}
