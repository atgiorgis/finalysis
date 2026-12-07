package com.finalysis.vault;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Where a feature may keep files inside the vault (docs/plans/phase-8.md §4.1, §7): only while the vault is unlocked,
 * and never with the vault off (the plain dev database has no encrypted volume). The one vault class features use
 * beyond its two events; it hands out folders and the volume's free room, nothing else.
 */
public class VaultFiles {

    private final VaultService vault;

    VaultFiles(VaultService vault) {
        this.vault = vault;
    }

    /** {@code <mount>/tls}: the LAN listener's CA and server keys (§9.2). Empty while locked, or with the vault off. */
    public Optional<Path> tlsDirectory() {
        return folder("tls");
    }

    /** {@code <mount>/statements}: kept statement files. Empty while locked, or with the vault off. */
    public Optional<Path> statementsDirectory() {
        return folder("statements");
    }

    /** {@code <mount>/receipts}: receipts attached to transactions (Phase 10 step 10-13b). Empty while locked or off. */
    public Optional<Path> receiptsDirectory() {
        return folder("receipts");
    }

    /**
     * The vault volume's size and free room, in bytes. The database lives on the same volume, so what a feature
     * writes there competes with it.
     */
    public record Space(long totalBytes, long freeBytes) {
    }

    /** Empty while locked, or with the vault off. */
    public Optional<Space> space() {
        if (!vault.enabled() || vault.state() != VaultState.UNLOCKED) {
            return Optional.empty();
        }
        try {
            FileStore store = Files.getFileStore(vault.mountPoint());
            return Optional.of(new Space(store.getTotalSpace(), store.getUsableSpace()));
        } catch (IOException e) {
            throw new UncheckedIOException("the vault's free space could not be read", e);
        }
    }

    private Optional<Path> folder(String name) {
        if (!vault.enabled() || vault.state() != VaultState.UNLOCKED) {
            return Optional.empty();
        }
        return Optional.of(vault.mountPoint().resolve(name));
    }
}
