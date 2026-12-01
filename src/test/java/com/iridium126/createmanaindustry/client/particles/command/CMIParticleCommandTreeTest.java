package com.iridium126.createmanaindustry.client.particles.command;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;

class CMIParticleCommandTreeTest {
    private CommandDispatcher<CommandSourceStack> dispatcher() {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.register(CMIParticleCommand.commandTree());
        return dispatcher;
    }

    @Test void unifiedEmitGrammarAndRanges() {
        var dispatcher = dispatcher();
        accepts(dispatcher, "cmi particle emit mana_spark 1");
        accepts(dispatcher, "cmi particle emit mana_spark 1000000 0.1");
        accepts(dispatcher, "cmi particle emit mana_spark 1000000 3600");
        accepts(dispatcher, "cmi particle emit mana_spark 1000000 forever");
        rejects(dispatcher, "cmi particle emit mana_spark 0");
        rejects(dispatcher, "cmi particle emit mana_spark 4000001");
        rejects(dispatcher, "cmi particle emit mana_spark 1 0");
        rejects(dispatcher, "cmi particle emit mana_spark 1 3600.1");
        rejects(dispatcher, "cmi particle emit mana_spark");
    }

    @Test void manaBeamIsACompletableOneShotSource() {
        var dispatcher = dispatcher();
        accepts(dispatcher, "cmi particle emit mana_beam");
        rejects(dispatcher, "cmi particle emit mana_beam 1");
        rejects(dispatcher, "cmi particle emit mana_beam forever");
        var completion = new CommandDispatcher<CommandSourceStack>();
        completion.getRoot().addChild(dispatcher.getRoot().getChild("cmi").getChild("particle")
                .getChild("emit").getChild("mana_beam"));
        assertTrue(completion.getCompletionSuggestions(completion.parse("mana_b", null)).join().getList().stream()
                .anyMatch(suggestion -> suggestion.getText().equals("mana_beam")));
    }

    @Test void stormGeodeImpactIsACompletableOneShotSource() {
        var dispatcher = dispatcher();
        accepts(dispatcher, "cmi particle emit storm_geode_impact");
        accepts(dispatcher, "cmi particle emit storm_geode_impact 12");
        accepts(dispatcher, "cmi particle emit storm_geode_impact 20");
        rejects(dispatcher, "cmi particle emit storm_geode_impact 11.9");
        rejects(dispatcher, "cmi particle emit storm_geode_impact 20.1");
        rejects(dispatcher, "cmi particle emit storm_geode_impact 16 forever");
        var completion = new CommandDispatcher<CommandSourceStack>();
        completion.getRoot().addChild(dispatcher.getRoot().getChild("cmi").getChild("particle")
                .getChild("emit").getChild("storm_geode_impact"));
        assertTrue(completion.getCompletionSuggestions(completion.parse("storm_g", null)).join().getList().stream()
                .anyMatch(suggestion -> suggestion.getText().equals("storm_geode_impact")));
    }

    @Test void oldAndRemovedParticleCommandsAreAbsent() {
        var dispatcher = dispatcher();
        assertNull(dispatcher.getRoot().getChild("cmip"));
        var particle = dispatcher.getRoot().getChild("cmi").getChild("particle");
        assertNotNull(particle.getChild("emit"));
        assertNotNull(particle.getChild("anim"));
        assertNotNull(particle.getChild("clear"));
        assertNotNull(particle.getChild("status"));
        assertNotNull(particle.getChild("profile"));
        assertNotNull(particle.getChild("budget"));
        assertNotNull(particle.getChild("shaderpack"));
        assertNull(particle.getChild("spawn"));
        assertNull(particle.getChild("stream"));
        assertNull(particle.getChild("spray"));
        assertNull(particle.getChild("bench"));
        assertNull(particle.getChild("stats"));
        assertNull(particle.getChild("packagecollision"));
    }
    @Test void profilingSummaryAndOrganizedDetailsParse(){
        var dispatcher=dispatcher();
        accepts(dispatcher,"cmi particle profile");accepts(dispatcher,"cmi particle profile details");
        accepts(dispatcher,"cmi particle profile on");accepts(dispatcher,"cmi particle profile off");
        rejects(dispatcher,"cmi particle profile details on");
        accepts(dispatcher,"cmi particle profile frames 30");accepts(dispatcher,"cmi particle profile frames 900");
        accepts(dispatcher,"cmi particle profile frames cancel");
        rejects(dispatcher,"cmi particle profile frames 0");rejects(dispatcher,"cmi particle profile frames 901");
        accepts(dispatcher,"cmi particle profile capture photon_dense_A");rejects(dispatcher,"cmi particle profile capture");
        rejects(dispatcher,"cmi particle profile querysequence moving_A 15");rejects(dispatcher,"cmi particle profile querysequence moving_A 129");rejects(dispatcher,"cmi particle profile querysequence moving_A");
        // No experimental backend can be enabled before its qualification gates pass.
        rejects(dispatcher,"cmi particle profile backend grid100");
        accepts(dispatcher,"cmi particle profile hardware status");for(String backend:new String[]{"auto","gl","rt"})rejects(dispatcher,"cmi particle profile backend "+backend);
        for(String backend:new String[]{"rt-aabb","rt-triangle","tensor","tensor-control","cuda-control","copy"})rejects(dispatcher,"cmi particle profile backend "+backend);
    }
    @Test void shaderpackSummaryAndDetailsParse(){
        var dispatcher=dispatcher();accepts(dispatcher,"cmi particle shaderpack status");
        accepts(dispatcher,"cmi particle shaderpack status details");rejects(dispatcher,"cmi particle shaderpack status details on");
    }
    @Test void packagePreviewCommandParses() {
        var dispatcher=dispatcher();
        accepts(dispatcher,"cmi particle packagepreview 0");accepts(dispatcher,"cmi particle packagepreview 131072");
        accepts(dispatcher,"cmi particle status");
        rejects(dispatcher,"cmi particle packagepreview 131073");
        rejects(dispatcher,"cmi particle packagecollision");rejects(dispatcher,"cmi particle packagecollision capture");
        rejects(dispatcher,"cmi particle packagecollision clear");
    }

    @Test void amountLimitsDependOnEmissionSourceAndDuration() {
        assertNull(CMIParticleCommand.amountValidationError(false, false, 1));
        assertNull(CMIParticleCommand.amountValidationError(false, false, 4_000_000));
        assertNotNull(CMIParticleCommand.amountValidationError(false, false, 4_000_001));
        assertNull(CMIParticleCommand.amountValidationError(false, true, 1));
        assertNull(CMIParticleCommand.amountValidationError(false, true, 1_000_000));
        assertNotNull(CMIParticleCommand.amountValidationError(false, true, 1_000_001));
        assertNull(CMIParticleCommand.amountValidationError(true, false, 1));
        assertNull(CMIParticleCommand.amountValidationError(true, false, 2_000));
        assertNotNull(CMIParticleCommand.amountValidationError(true, false, 2_001));
        assertNotNull(CMIParticleCommand.amountValidationError(true, true, 1));
    }

    @Test void durationRejectsNonFiniteAndOutOfRangeValues() {
        assertNull(CMIParticleCommand.durationValidationError(true, 0.1f));
        assertNull(CMIParticleCommand.durationValidationError(true, 3600f));
        assertNull(CMIParticleCommand.durationValidationError(true, -1f));
        assertNotNull(CMIParticleCommand.durationValidationError(true, Float.NaN));
        assertNotNull(CMIParticleCommand.durationValidationError(true, Float.POSITIVE_INFINITY));
        assertNotNull(CMIParticleCommand.durationValidationError(true, 0f));
        assertNotNull(CMIParticleCommand.durationValidationError(true, 3600.1f));
        assertNull(CMIParticleCommand.durationValidationError(false, Float.NaN));
    }

    private static void accepts(CommandDispatcher<CommandSourceStack> dispatcher, String command) {
        var parsed = dispatcher.parse(command, null);
        assertTrue(parsed.getExceptions().isEmpty(), () -> command + " -> " + parsed.getExceptions());
        assertFalse(parsed.getReader().canRead(), () -> "Unparsed input: " + parsed.getReader().getRemaining());
    }

    private static void rejects(CommandDispatcher<CommandSourceStack> dispatcher, String command) {
        var parsed = dispatcher.parse(command, null);
        assertTrue(!parsed.getExceptions().isEmpty() || parsed.getReader().canRead()
                || parsed.getContext().getCommand() == null, command);
    }
}
