package com.zestiex.orbitalpotions.command;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PotionCommandTest {

    @Test
    void usesOrbitalPotionAsRootCommand() {
        assertEquals("orbital-potion", PotionCommand.ROOT_COMMAND);
    }
}
