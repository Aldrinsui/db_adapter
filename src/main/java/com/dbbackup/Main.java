package com.dbbackup;

import com.dbbackup.cli.CliApplication;

/**
 * Entry point for the db-backup CLI utility.
 */
public final class Main {
    public static void main(String[] args) {
        int exitCode = new CliApplication().run(args);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }
}
