package io.cleanroom.lbp2900.capt;

/**
 * Open-source documented Canon CAPT v1.0 command opcodes, status register masks,
 * and LBP2900 600-DPI engine geometry constants.
 *
 * <p>Wire framing: Every CAPT command starts with a 4-byte little-endian header:
 * {@code [opcode_lo, opcode_hi, total_len_lo, total_len_hi]} where {@code total_len}
 * equals {@code 4 + payload.length}.
 */
public final class CaptConstants {

    private CaptConstants() {}

    // Native resolution of Canon LBP2900 laser engine
    public static final int ENGINE_DPI = 600;
    public static final int BAND_LINES_DEFAULT = 70;
    public static final int MAX_DATA_PACKET_PAYLOAD = 65500;

    // CAPT 16-bit Command Opcodes (Little-Endian on wire: e.g. 0xA1A1 -> A1 A1, 0xE0A0 -> A0 E0)
    public static final int CAPT_NOP            = 0xA0A0;
    public static final int CAPT_CHKJOBSTAT     = 0xA0A1;
    public static final int CAPT_CHKXSTATUS     = 0xA0A8;
    public static final int CAPT_IDENT          = 0xA1A1;
    public static final int CAPT_JOB_SETUP      = 0xA2A0;
    public static final int CAPT_IEEE1284_EN    = 0xA3A2;

    public static final int CAPT_PRINT_DATA     = 0xC0A0;
    public static final int CAPT_PRINT_DATA_END = 0xC0A4;

    public static final int CAPT_PAGE_PARM_0    = 0xD0A0; // Paper & raster dimensions
    public static final int CAPT_PAGE_PARM_1    = 0xD0A1; // Toner density & margin config
    public static final int CAPT_PAGE_PARM_2    = 0xD0A2; // Engine mode flags
    public static final int CAPT_HISCOA_PARMS   = 0xD0A4; // Hi-SCoA decompression table shifts
    public static final int CAPT_SET_PARMS      = 0xD0A9; // Multi-subcommand page parameter container

    public static final int CAPT_CHKSTATUS      = 0xE0A0;
    public static final int CAPT_START_2        = 0xE0A2;
    public static final int CAPT_START_1        = 0xE0A3;
    public static final int CAPT_START_3        = 0xE0A4;
    public static final int CAPT_START_PAGE     = 0xE0A5;
    public static final int CAPT_FIRE           = 0xE0A7;
    public static final int CAPT_PAGE_END       = 0xE0A9;
    public static final int CAPT_RESERVE_UNIT   = 0xE1A1;

    // Status bitmasks in basic/extended status replies (0xE0A0 and 0xA0A8)
    // Reply bytes [4..5] = STATUS0 (16-bit LE), bytes [6..7] = STATUS1 (16-bit LE in 0xA0A8)
    public static final int STATUS0_NOT_READY   = 0x0001;
    public static final int STATUS0_NO_PAPER    = 0x0002; // Bit 1: Paper empty / manual feed wait
    public static final int STATUS0_JAM_OR_DOOR = 0x0004; // Cover open or paper jam
    public static final int STATUS0_BUFFER_FULL = 0x0008; // Printer RAM full - pause C0A0 streaming
    public static final int STATUS0_PRINTING    = 0x0010;
    public static final int STATUS0_XSTATUS_CHG = 0x0080;
    public static final int STATUS0_FATAL_ERR   = 0x8000;

    public static final int STATUS1_BUTTON_WAIT = 0x0004;
    public static final int STATUS1_WARMING_UP  = 0x0040;
    public static final int STATUS1_NO_PRINT    = 0x1000;
    public static final int STATUS1_PAPER_OUT   = 0x4000; // Bit 14 in extended status

    // Polling & bounded wait safeguards (prevents infinite wait loops on freak status stalls)
    public static final int POLL_INTERVAL_MS = 100;
    public static final int WAIT_READY_TIMEOUT_MS = 25_000;
    public static final int WAIT_PAGE_OUT_TIMEOUT_MS = 45_000;
}
