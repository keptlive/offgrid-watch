import com.iwearlink.offgrid.LoraKissCodec;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Host JVM unit tests for OffGrid Watch KISS framing, Heltec V4 / Croton Mesh wire codec,
 * RSSI/SNR stats, and peer table tracking.
 *
 * Run:
 *   javac -d /tmp/ogt src/com/iwearlink/offgrid/LoraKissCodec.java tests/LoraKissTest.java
 *   java -cp /tmp/ogt LoraKissTest
 */
public final class LoraKissTest {

    private static int checks = 0;

    private static void check(boolean cond, String what) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + what);
    }

    public static void main(String[] args) throws Exception {
        // 1. Constants & FCC Part 15.247 DTS preset metadata
        check("918.5 MHz · SF12 / 500 kHz DTS".equals(LoraKissCodec.FCC_DTS_PRESET_LABEL),
                "FCC Part 15.247 DTS label exact");
        check(LoraKissCodec.FCC_DTS_FREQ_HZ == 918_500_000 && LoraKissCodec.FCC_DTS_BW_HZ == 500_000
                && LoraKissCodec.FCC_DTS_SF == 12 && LoraKissCodec.FCC_DTS_CR == 6,
                "FCC DTS numeric PHY constants");

        // 2. RNode DETECT request frame
        byte[] detect = LoraKissCodec.buildRNodeDetectFrame();
        check(Arrays.equals(detect, new byte[]{
                LoraKissCodec.FEND, LoraKissCodec.CMD_DETECT, LoraKissCodec.DETECT_REQ, LoraKissCodec.FEND
        }), "RNode DETECT frame bytes");

        // 3. KISS escaping of 0xC0 (FEND) and 0xDB (FESC) + roundtrip decode
        byte[] trickyPayload = new byte[]{
                0x01, LoraKissCodec.FEND, 0x02, LoraKissCodec.FESC, 0x03,
                LoraKissCodec.FESC, LoraKissCodec.FEND, LoraKissCodec.TFEND, LoraKissCodec.TFESC, 0x7F
        };
        byte[] wrapped = LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, trickyPayload);
        check(wrapped[0] == LoraKissCodec.FEND && wrapped[wrapped.length - 1] == LoraKissCodec.FEND,
                "KISS outer FEND delimiters");
        // Ensure no raw 0xC0 appears inside frame body
        for (int i = 1; i < wrapped.length - 1; i++) {
            check(wrapped[i] != LoraKissCodec.FEND, "no unescaped 0xC0 inside KISS frame at " + i);
        }
        LoraKissCodec.KissDecoder dec = new LoraKissCodec.KissDecoder();
        List<LoraKissCodec.KissFrame> single = dec.feed(wrapped);
        check(single.size() == 1, "decoded 1 escaped frame");
        check(single.get(0).cmd == LoraKissCodec.CMD_DATA, "escaped frame cmd=CMD_DATA");
        check(Arrays.equals(single.get(0).payload, trickyPayload), "escaped payload exact roundtrip");

        // 4. Multi-chunk BLE 20-byte & 7-byte MTU split reassembly + back-to-back RSSI/SNR/DATA block
        byte[] chatBytes = LoraKissCodec.encodeChatPacket("Base-V4", "Trail clear at Mile 4 \uD83C\uDFD4");
        byte[] rxBlock = LoraKissCodec.buildRxStatAndDataBlock(-112, -6.75f, chatBytes);
        // Prepend leading line noise + append a second back-to-back frame sharing a single FEND
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        stream.write(new byte[]{ 0x55, 0x44, 0x33 }); // pre-FEND noise
        stream.write(rxBlock, 0, rxBlock.length);
        // Add a back-to-back ping frame sharing the trailing FEND of rxBlock (no double 0xC0)
        byte[] pingFrame = LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, LoraKissCodec.encodePingPacket("Ridge-R1"));
        stream.write(pingFrame, 1, pingFrame.length - 1); // skip leading FEND to test shared FEND
        byte[] wire = stream.toByteArray();

        dec.reset();
        List<LoraKissCodec.KissFrame> reassembled = new ArrayList<>();
        for (int pos = 0; pos < wire.length; pos += 7) {
            int len = Math.min(7, wire.length - pos);
            reassembled.addAll(dec.feed(wire, pos, len));
        }
        check(reassembled.size() == 4, "reassembled 4 frames across 7-byte chunks, got " + reassembled.size());
        check(reassembled.get(0).cmd == LoraKissCodec.CMD_STAT_RSSI, "frame 0 is STAT_RSSI");
        check(LoraKissCodec.decodeRssiDbm(reassembled.get(0).payload[0]) == -112, "RSSI=-112 dBm decoded");
        check(reassembled.get(1).cmd == LoraKissCodec.CMD_STAT_SNR, "frame 1 is STAT_SNR");
        check(Math.abs(LoraKissCodec.decodeSnrDb(reassembled.get(1).payload[0]) - (-6.75f)) < 0.01f,
                "negative SNR=-6.75 dB decoded");
        check(reassembled.get(2).cmd == LoraKissCodec.CMD_DATA, "frame 2 is chat CMD_DATA");
        LoraKissCodec.DecodedPacket dpChat = LoraKissCodec.decodePayload(reassembled.get(2).payload);
        check(dpChat != null && dpChat.kind == LoraKissCodec.PacketKind.CHAT, "chat kind decoded");
        check("Base-V4".equals(dpChat.sender), "chat sender decoded");
        check("Trail clear at Mile 4 \uD83C\uDFD4".equals(dpChat.text), "UTF-8 emoji text intact");

        check(reassembled.get(3).cmd == LoraKissCodec.CMD_DATA, "frame 3 shared-FEND ping CMD_DATA");
        LoraKissCodec.DecodedPacket dpPing = LoraKissCodec.decodePayload(reassembled.get(3).payload);
        check(dpPing != null && dpPing.kind == LoraKissCodec.PacketKind.PING, "ping kind decoded");
        check("Ridge-R1".equals(dpPing.sender), "ping sender decoded");

        // 5. Positive SNR & RSSI bounds
        check(LoraKissCodec.decodeRssiDbm(LoraKissCodec.encodeRssiByte(-45)) == -45, "RSSI -45 dBm");
        check(Math.abs(LoraKissCodec.decodeSnrDb(LoraKissCodec.encodeSnrByte(11.5f)) - 11.5f) < 0.01f,
                "positive SNR +11.5 dB");

        // 6. Heltec V4 0.4.1-mesh Reticulum PLAIN CM chat, !ping, peer beacon, and plain UTF-8 fallback
        byte[] rnsChat = LoraKissCodec.encodeReticulumChatPacket("croton", "Hudson-V4", "Check in from summit");
        check(rnsChat.length > 23, "Reticulum PLAIN packet encoded");
        LoraKissCodec.DecodedPacket rnsDec = LoraKissCodec.decodePayload(rnsChat);
        check(rnsDec != null && rnsDec.reticulumWrapped && rnsDec.kind == LoraKissCodec.PacketKind.CHAT,
                "Reticulum CM chat decoded");
        check("Hudson-V4".equals(rnsDec.sender) && "Check in from summit".equals(rnsDec.text),
                "Reticulum CM sender & text intact");

        byte[] rnsPing = LoraKissCodec.encodeReticulumPingPacket("croton", "AtticHub");
        LoraKissCodec.DecodedPacket rnsPingDec = LoraKissCodec.decodePayload(rnsPing);
        check(rnsPingDec != null && rnsPingDec.kind == LoraKissCodec.PacketKind.PING
                && "AtticHub".equals(rnsPingDec.sender), "Reticulum !ping decoded as PING");

        byte[] rnsBeacon = LoraKissCodec.encodeReticulumPeerBeacon("croton", "Hilltop-R1", "Relay-V4");
        LoraKissCodec.DecodedPacket rnsBeaconDec = LoraKissCodec.decodePayload(rnsBeacon);
        check(rnsBeaconDec != null && rnsBeaconDec.kind == LoraKissCodec.PacketKind.PEER_BEACON
                && "Hilltop-R1".equals(rnsBeaconDec.sender) && "Relay-V4".equals(rnsBeaconDec.text),
                "Reticulum peer beacon decoded");

        LoraKissCodec.DecodedPacket plainFallback = LoraKissCodec.decodePayload(
                "Generic RNode hello world".getBytes(StandardCharsets.UTF_8));
        check(plainFallback != null && plainFallback.kind == LoraKissCodec.PacketKind.RAW_TEXT
                && "Generic RNode hello world".equals(plainFallback.text), "plain UTF-8 fallback decoded");

        // 7. CROTON_INFO parser + FCC DTS config sequence frame count
        Map<String, String> info = LoraKissCodec.parseCrotonInfo(
                "fw=0.4.1-mesh;role=field;freq=918500000;sf=12;bw=500000;cr=6;station=Croton;HQ=1");
        check("0.4.1-mesh".equals(info.get("fw")) && "field".equals(info.get("role"))
                && "500000".equals(info.get("bw")) && "Croton;HQ=1".equals(info.get("station")),
                "CROTON_INFO parsed including trailing station");

        dec.reset();
        List<LoraKissCodec.KissFrame> dtsFrames = dec.feed(LoraKissCodec.buildFccDtsConfigFrames());
        check(dtsFrames.size() == 7, "FCC DTS config emits 7 KISS frames");
        check(dtsFrames.get(0).cmd == LoraKissCodec.CMD_DETECT
                && dtsFrames.get(1).cmd == LoraKissCodec.CMD_FREQUENCY
                && dtsFrames.get(2).cmd == LoraKissCodec.CMD_BANDWIDTH
                && dtsFrames.get(6).cmd == LoraKissCodec.CMD_RADIO_STATE, "FCC DTS frame sequence order");

        // 8. PeerTable tracking: own callsign ignored, update moves to top, bounded capacity
        LoraKissCodec.PeerTable table = new LoraKissCodec.PeerTable(3);
        check(table.record("WATCH", "Self", -60, 10f, 1000L, "watch") == null, "own callsign ignored");
        table.record("NodeA", "Field", -95, 4.0f, 1000L, "WATCH");
        table.record("NodeB", "Base", -78, 9.5f, 2000L, "WATCH");
        table.record("NodeC", "Relay", -104, -1.5f, 3000L, "WATCH");
        table.record("NodeD", "Hiker", -88, 6.0f, 4000L, "WATCH");
        check(table.size() == 3, "peer table capped at maxPeers=3");
        List<LoraKissCodec.PeerInfo> snap = table.snapshot();
        check("NodeD".equals(snap.get(0).callsign) && "NodeC".equals(snap.get(1).callsign)
                && "NodeB".equals(snap.get(2).callsign), "oldest peer evicted, newest first");

        // Updating NodeB refreshes telemetry & promotes to index 0
        table.record("nodeb", "Attic", -71, 11.25f, 5000L, "WATCH");
        snap = table.snapshot();
        check("NodeB".equals(snap.get(0).callsign) && snap.get(0).rssi == -71
                && Math.abs(snap.get(0).snr - 11.25f) < 0.01f && "Attic".equals(snap.get(0).tag),
                "peer upsert promotes & updates telemetry");

        // 9. Callsign sanitization
        check("WATCH".equals(LoraKissCodec.sanitizeCallsign("   ")), "blank callsign defaults to WATCH");
        check("K2XYZ".equals(LoraKissCodec.sanitizeCallsign("K2:X|Y;Z")), "special wire separators stripped");

        // 10. Regression: Oversized KISS frame (> MAX_FRAME_BYTES) discarded whole, recovery on next FEND
        byte[] exactMax = new byte[LoraKissCodec.MAX_FRAME_BYTES];
        Arrays.fill(exactMax, (byte) 'A');
        byte[] tooBig = new byte[LoraKissCodec.MAX_FRAME_BYTES + 1];
        Arrays.fill(tooBig, (byte) 'B');
        byte[] tooBigEscaped = new byte[LoraKissCodec.MAX_FRAME_BYTES + 1];
        Arrays.fill(tooBigEscaped, (byte) 'C');
        tooBigEscaped[LoraKissCodec.MAX_FRAME_BYTES] = LoraKissCodec.FEND; // escaped byte pushes over max

        dec.reset();
        List<LoraKissCodec.KissFrame> exactRes = dec.feed(LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, exactMax));
        check(exactRes.size() == 1 && exactRes.get(0).payload.length == LoraKissCodec.MAX_FRAME_BYTES,
                "exact MAX_FRAME_BYTES frame accepted");

        ByteArrayOutputStream overStream = new ByteArrayOutputStream();
        byte[] badFrame1 = LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, tooBig);
        byte[] badFrame2 = LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, tooBigEscaped);
        byte[] goodAfter = LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, LoraKissCodec.encodePingPacket("Recover-1"));
        overStream.write(badFrame1, 0, badFrame1.length);
        overStream.write(badFrame2, 0, badFrame2.length);
        overStream.write(goodAfter, 0, goodAfter.length);
        dec.reset();
        List<LoraKissCodec.KissFrame> afterOver = dec.feed(overStream.toByteArray());
        check(afterOver.size() == 1, "oversized KISS frames discarded whole, got " + afterOver.size());
        LoraKissCodec.DecodedPacket recovered = LoraKissCodec.decodePayload(afterOver.get(0).payload);
        check(recovered != null && recovered.kind == LoraKissCodec.PacketKind.PING
                && "Recover-1".equals(recovered.sender), "valid frame after oversized KISS drop decodes cleanly");

        // 11. Regression: Non-chat Reticulum destinations (loramidi.range.*, loramidi.voice.*) return null
        byte[] rangePkt = LoraKissCodec.encodeReticulumPlainPacket(
                LoraKissCodec.plainDestinationHash("loramidi.range.croton"),
                "RNG:142.5m".getBytes(StandardCharsets.UTF_8));
        byte[] voicePkt = LoraKissCodec.encodeReticulumPlainPacket(
                LoraKissCodec.plainDestinationHash("loramidi.voice.croton"),
                "VOICE:CODEC2:FRAME".getBytes(StandardCharsets.UTF_8));
        check(LoraKissCodec.decodePayload(rangePkt, "croton") == null,
                "non-chat loramidi.range.* Reticulum packet returns null");
        check(LoraKissCodec.decodePayload(voicePkt, "croton") == null,
                "non-chat loramidi.voice.* Reticulum packet returns null");

        // 12. Regression: Croton E2EE CE / KA / KQ control envelopes on chat destination are ignored
        byte[] chatDest = LoraKissCodec.crotonChatDest("croton");
        byte[] cePkt = LoraKissCodec.encodeReticulumPlainPacket(chatDest,
                "CE\u0001\u0002cipherpayload1234567890".getBytes(StandardCharsets.UTF_8));
        byte[] kaPkt = LoraKissCodec.encodeReticulumPlainPacket(chatDest,
                "KA:Base-V4:pubkey-hex-0123456789".getBytes(StandardCharsets.UTF_8));
        byte[] kqPkt = LoraKissCodec.encodeReticulumPlainPacket(chatDest,
                "KQ:WATCH:request-key".getBytes(StandardCharsets.UTF_8));
        check(LoraKissCodec.decodePayload(cePkt, "croton") == null, "CE E2EE packet ignored");
        check(LoraKissCodec.decodePayload(kaPkt, "croton") == null, "KA key-announce packet ignored");
        check(LoraKissCodec.decodePayload(kqPkt, "croton") == null, "KQ key-query packet ignored");

        // 13. Regression: Custom activeChannel match & cross-channel isolation
        byte[] summitChat = LoraKissCodec.encodeReticulumChatPacket("Summit-9", "Peak-V4", "On summit channel");
        byte[] summitBeacon = LoraKissCodec.encodeReticulumPeerBeacon("Summit-9", "Peak-V4", "Base");
        check(LoraKissCodec.decodePayload(summitChat, "croton") == null,
                "custom channel chat ignored on default croton channel");
        check(LoraKissCodec.decodePayload(summitBeacon, "croton") == null,
                "custom channel peer beacon ignored on default croton channel");
        LoraKissCodec.DecodedPacket summitDec = LoraKissCodec.decodePayload(summitChat, "summit-9");
        check(summitDec != null && summitDec.kind == LoraKissCodec.PacketKind.CHAT
                && "Peak-V4".equals(summitDec.sender) && "On summit channel".equals(summitDec.text),
                "custom activeChannel chat decodes cleanly");
        LoraKissCodec.DecodedPacket summitBeaconDec = LoraKissCodec.decodePayload(summitBeacon, "SUMMIT-9");
        check(summitBeaconDec != null && summitBeaconDec.kind == LoraKissCodec.PacketKind.PEER_BEACON
                && "Peak-V4".equals(summitBeaconDec.sender), "custom activeChannel beacon decodes cleanly");

        // 14. Regression: DM target preserved & optional ownCallsign filtering
        byte[] dmPkt = LoraKissCodec.encodeReticulumChatPacket("croton", "Base-V4", "WATCH", "Meet at ridge");
        LoraKissCodec.DecodedPacket dmNoFilter = LoraKissCodec.decodePayload(dmPkt, "croton");
        check(dmNoFilter != null && dmNoFilter.kind == LoraKissCodec.PacketKind.CHAT
                && "Base-V4".equals(dmNoFilter.sender)
                && "WATCH".equals(dmNoFilter.target)
                && dmNoFilter.isDirectMessage()
                && "Meet at ridge".equals(dmNoFilter.text), "DM target decoded and preserved");
        LoraKissCodec.DecodedPacket dmForMe = LoraKissCodec.decodePayload(dmPkt, "croton", "watch");
        check(dmForMe != null && "WATCH".equals(dmForMe.target) && "Meet at ridge".equals(dmForMe.text),
                "DM addressed to ownCallsign passes case-insensitive filter");
        check(LoraKissCodec.decodePayload(dmPkt, "croton", "OTHER") == null,
                "DM addressed to another callsign filtered out when ownCallsign provided");
        LoraKissCodec.DecodedPacket bcastWithOwn = LoraKissCodec.decodePayload(rnsChat, "croton", "OTHER");
        check(bcastWithOwn != null && !bcastWithOwn.isDirectMessage() && "".equals(bcastWithOwn.target),
                "broadcast chat passes when ownCallsign provided");

        // 15. Regression: Plain UTF-8 starting with 'H' (>= 35 bytes) not falsely dropped as Reticulum
        String longH = "Hello everyone on plain RNode text channel 918.5 MHz!";
        LoraKissCodec.DecodedPacket plainLongH = LoraKissCodec.decodePayload(longH.getBytes(StandardCharsets.UTF_8));
        check(plainLongH != null && plainLongH.kind == LoraKissCodec.PacketKind.RAW_TEXT
                && longH.equals(plainLongH.text), "long plain UTF-8 starting with 'H' decodes cleanly");

        System.out.println("OFFGRID_LORA_KISS_VERIFIED checks=" + checks);
    }
}
