package com.paysim.payments.e2e;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Integration test that verifies the e2e scenario runner (make e2e) works end‑to‑end.
 * It simply executes the script and asserts a successful exit code.
 */
class E2eIT {

    @Test
    void makeE2eRunsSuccessfully() throws Exception {
        ProcessBuilder pb = new ProcessBuilder("make", "e2e");
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        int exit = proc.waitFor();
        assertEquals(0, exit, "make e2e should exit with code 0");
    }
}