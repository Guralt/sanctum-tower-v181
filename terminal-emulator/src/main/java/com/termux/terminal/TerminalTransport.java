package com.termux.terminal;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Transport interface allowing {@link TerminalSession} to attach to an external
 * stream-backed shell (such as an SSH shell channel) instead of a local PTY subprocess.
 */
public interface TerminalTransport {

    InputStream getInputStream() throws IOException;

    OutputStream getOutputStream() throws IOException;

    void resize(int columns, int rows, int cellWidthPixels, int cellHeightPixels);

    int waitForExit() throws InterruptedException;

    void close();
}
