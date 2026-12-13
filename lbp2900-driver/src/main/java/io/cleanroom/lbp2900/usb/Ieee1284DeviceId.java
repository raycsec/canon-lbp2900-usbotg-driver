package io.cleanroom.lbp2900.usb;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Parses IEEE-1284 Device ID strings returned by USB Printer Class GET_DEVICE_ID (0xA1, 0x00).
 * Typical Canon LBP2900 response:
 * {@code MFG:Canon;MDL:LBP2900;CMD:CAPT;VER:1.0;CLS:PRINTER;DES:Canon LBP2900;}
 */
public final class Ieee1284DeviceId {

    private final String rawString;
    private final Map<String, String> fields;

    public Ieee1284DeviceId(String rawString) {
        this.rawString = rawString == null ? "" : rawString.trim();
        Map<String, String> map = new LinkedHashMap<>();
        for (String token : this.rawString.split(";")) {
            int colon = token.indexOf(':');
            if (colon > 0) {
                String k = token.substring(0, colon).trim().toUpperCase(Locale.ROOT);
                String v = token.substring(colon + 1).trim();
                map.put(k, v);
            }
        }
        this.fields = Collections.unmodifiableMap(map);
    }

    /**
     * Parses raw USB GET_DEVICE_ID response where the first 2 bytes are big-endian total length.
     */
    public static Ieee1284DeviceId fromUsbControlBuffer(byte[] buffer, int bytesRead) {
        if (buffer == null || bytesRead <= 2) {
            return new Ieee1284DeviceId("");
        }
        int declaredLen = ((buffer[0] & 0xFF) << 8) | (buffer[1] & 0xFF);
        int payloadBytes;
        if (declaredLen >= 2 && declaredLen <= bytesRead) {
            payloadBytes = declaredLen - 2;
        } else {
            payloadBytes = bytesRead - 2;
        }
        String text = new String(buffer, 2, Math.max(0, payloadBytes), StandardCharsets.US_ASCII);
        return new Ieee1284DeviceId(text);
    }

    public String getRawString() {
        return rawString;
    }

    public String getManufacturer() {
        String mfg = fields.get("MFG");
        return mfg != null ? mfg : fields.getOrDefault("MANUFACTURER", "");
    }

    public String getModel() {
        String mdl = fields.get("MDL");
        return mdl != null ? mdl : fields.getOrDefault("MODEL", "");
    }

    public String getCommandSet() {
        String cmd = fields.get("CMD");
        return cmd != null ? cmd : fields.getOrDefault("COMMAND SET", "");
    }

    public Map<String, String> getFields() {
        return fields;
    }

    public boolean isCaptSupported() {
        return getCommandSet().toUpperCase(Locale.ROOT).contains("CAPT");
    }

    public boolean isLbp2900Family() {
        String mdl = getModel().toUpperCase(Locale.ROOT);
        return mdl.contains("LBP2900") || mdl.contains("LBP-2900") || mdl.contains("LBP3000");
    }

    @Override
    public String toString() {
        return "Ieee1284DeviceId{mfg='" + getManufacturer()
                + "', mdl='" + getModel()
                + "', cmd='" + getCommandSet() + "'}";
    }
}
