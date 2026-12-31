package org.krmdemo.sitesvisits;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * How many different people came on one day, without a cookie and without a list of them (HyperLogLog).
 *
 * <p>The address and the browser of a visit are mixed with a random number of the day into a hash. Only this much of the
 * hash is kept: one of {@link #REGISTERS} registers, and in it the longest run of zeros seen so far. The same visitor
 * gives the same run again and changes nothing, so the registers tell how many different ones there were (about 5% off),
 * but not who. The random number is replaced the next day, so a visitor of two days is counted on each of them.
 */
final class People {

    static final int REGISTERS = 512;
    private static final int BITS = 9;

    private static final Set<String> HOSTING = hosting();

    /** What one visit leaves: at least {@code zeros} in {@code register}. */
    record Mark(int register, long zeros) {
    }

    private People() {
    }

    /** True for a network that rents out computers, where a browser is a program ({@code hosting-networks.txt}). */
    static boolean isProgram(Map<String, String> headers) {
        return HOSTING.contains(headers.getOrDefault("cloudfront-viewer-asn", "").strip());
    }

    /** The mark of a visit, or null when its address is unknown. */
    static Mark mark(String random, Map<String, String> headers) {
        String network = network(headers.getOrDefault("x-forwarded-for", "").split(",")[0].strip());
        return network == null ? null : mark(random + "|" + network + "|" + headers.getOrDefault("user-agent", ""));
    }

    static Mark mark(String text) {
        byte[] hash;
        try {
            hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        long bits = java.nio.ByteBuffer.wrap(hash).getLong();
        return new Mark((int) (bits >>> (64 - BITS)), Math.min(64 - BITS, Long.numberOfLeadingZeros(bits << BITS)) + 1L);
    }

    /** IPv4 whole, of IPv6 the first half: the second half changes by itself on the same device. */
    static String network(String address) {
        if (!address.matches("[0-9.]{7,15}|[0-9a-fA-F:.]*:[0-9a-fA-F:.]*")) {
            return null;
        }
        try {
            byte[] bytes = InetAddress.getByName(address).getAddress();
            return HexFormat.of().formatHex(bytes.length == 16 ? Arrays.copyOf(bytes, 8) : bytes);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    static String register(int i) {
        return "u" + i;
    }

    /** How many different visitors left these registers. */
    static long estimate(Map<String, Long> registers) {
        double sum = 0;
        int empty = 0;
        for (int i = 0; i < REGISTERS; i++) {
            long zeros = registers.getOrDefault(register(i), 0L);
            sum += Math.pow(2, -zeros);
            empty += zeros == 0 ? 1 : 0;
        }
        double many = 0.7213 / (1 + 1.079 / REGISTERS) * REGISTERS * REGISTERS / sum;
        return Math.round(many <= 2.5 * REGISTERS && empty > 0 ? REGISTERS * Math.log((double) REGISTERS / empty) : many);
    }

    private static Set<String> hosting() {
        try (InputStream in = People.class.getResourceAsStream("/hosting-networks.txt")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                .filter(line -> !line.startsWith("#") && !line.isBlank())
                .map(line -> line.split(" ")[0]).collect(Collectors.toUnmodifiableSet());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
