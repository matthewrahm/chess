package ui;

import java.io.Console;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Scanner;

/** Reads terminal input, hiding passwords when a system console is available. */
public class ConsoleInput {
    private final Scanner scanner;
    private final Console console;
    private String activePrompt;

    public ConsoleInput(InputStream input, Console console) {
        scanner = new Scanner(input, StandardCharsets.UTF_8);
        this.console = console;
    }

    public String read(String prompt, PrintStream output, boolean secret) {
        synchronized (output) {
            activePrompt = prompt;
            output.print(prompt);
            output.flush();
        }
        try {
            return readValue(secret);
        } finally {
            synchronized (output) {
                activePrompt = null;
            }
        }
    }

    /** Writes a complete asynchronous event without splitting a board or losing the current prompt. */
    public void showEvent(PrintStream output, Runnable display) {
        synchronized (output) {
            if (activePrompt != null) {
                output.println();
            }
            display.run();
            if (activePrompt != null) {
                output.print(activePrompt);
            }
            output.flush();
        }
    }

    private String readValue(boolean secret) {
        if (console == null) {
            return scanner.hasNextLine() ? scanner.nextLine() : null;
        }
        if (!secret) {
            return console.readLine();
        }
        char[] password = console.readPassword();
        if (password == null) {
            return null;
        }
        try {
            return new String(password);
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
