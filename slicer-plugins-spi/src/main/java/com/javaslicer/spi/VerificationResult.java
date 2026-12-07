package com.javaslicer.spi;

public record VerificationResult(
        boolean success,
        String command,
        int exitCode,
        String output
) {
    public static VerificationResult skipped() {
        return new VerificationResult(true, "skipped", 0, "Verification skipped by configuration.");
    }
}
