package com.microsoft.azure.vmagent.scaleset;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.File;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * The record of the scale set instances the plugin added.
 */
@WithJenkins
class ScaleSetInstanceRegistryTest {

    private static final ScaleSetInstance FIRST = new ScaleSetInstance("vmss-rg", "agents", "1");
    private static final ScaleSetInstance SECOND = new ScaleSetInstance("vmss-rg", "agents", "2");

    @Test
    void countsTheInstancesOfEachTemplateOfACloud(JenkinsRule j) {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        registry.register("azure", "linux", List.of(FIRST, SECOND));
        registry.register("azure", "windows", List.of(new ScaleSetInstance("vmss-rg", "windows", "1")));
        registry.register("other", "linux", List.of(new ScaleSetInstance("other-rg", "agents", "1")));

        assertThat(registry.countsByTemplate("azure"), is(Map.of("linux", 2, "windows", 1)));

        registry.unregister(FIRST);
        assertThat(registry.countsByTemplate("azure"), is(Map.of("linux", 1, "windows", 1)));
    }

    @Test
    void survivesARestart(JenkinsRule j, @TempDir File dir) {
        File file = new File(dir, "instances.xml");
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(file);
        registry.register("azure", "linux", List.of(FIRST, SECOND));
        registry.keep(SECOND);
        registry.unregister(FIRST);

        List<ScaleSetInstanceRegistry.Entry> entries = new ScaleSetInstanceRegistry(file).getEntries();
        assertThat(entries.stream().map(ScaleSetInstanceRegistry.Entry::getInstance).toList(), contains(SECOND));
        assertThat(entries.get(0).isKept(), is(true));
        assertThat(entries.get(0).getCloudName(), is("azure"));
        assertThat(entries.get(0).getTemplateName(), is("linux"));
    }

    @Test
    void instancesAreTheSameWhateverTheCaseOfTheScaleSetName(JenkinsRule j) {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        registry.register("azure", "linux", List.of(FIRST));
        registry.unregister(new ScaleSetInstance("VMSS-RG", "Agents", "1"));

        assertThat(registry.getEntries(), empty());
    }

    @Test
    void aScaleOutThatWasRunningWhenJenkinsStoppedIsAbandonedAfterARestart(JenkinsRule j, @TempDir File dir) {
        File file = new File(dir, "instances.xml");
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(file);
        ScaleSetInstanceRegistry.PendingScaleOut running = registry.startScaleOut("azure", "linux", "vmss-rg",
                "agents", "set-1", Set.of("0"), false);
        ScaleSetInstanceRegistry.PendingScaleOut finished = registry.startScaleOut("azure", "linux", "vmss-rg",
                "agents", "set-1", Set.of("0", "1"), false);
        registry.register("azure", "linux", List.of(SECOND), finished);
        assertThat(registry.getAbandonedScaleOuts(), empty());

        ScaleSetInstanceRegistry restarted = new ScaleSetInstanceRegistry(file);
        List<ScaleSetInstanceRegistry.PendingScaleOut> abandoned = restarted.getAbandonedScaleOuts();
        assertThat(abandoned.size(), is(1));
        assertThat(abandoned.get(0).getBefore(), is(Set.of("0")));
        assertThat(abandoned.get(0).getScaleSetId(), is("set-1"));

        // the instances it added that are not known yet are recorded, so that the clean up deletes them
        restarted.resolve(abandoned.get(0), List.of(FIRST, SECOND));
        assertThat(restarted.getAbandonedScaleOuts(), empty());
        assertThat(restarted.getEntries().stream().map(ScaleSetInstanceRegistry.Entry::getInstance).toList(),
                containsInAnyOrder(FIRST, SECOND));
        assertThat(restarted.countsByTemplate("azure"), is(Map.of("linux", 2)));
        assertThat(new ScaleSetInstanceRegistry(file).getAbandonedScaleOuts(), empty());
        assertThat(running.getCloudName(), is("azure"));
    }

    @Test
    void aScaleOutWhoseInstancesCouldNotBeListedIsAbandoned(JenkinsRule j) {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        ScaleSetInstanceRegistry.PendingScaleOut scaleOut = registry.startScaleOut("azure", "linux", "vmss-rg",
                "agents", null, Set.of(), false);

        registry.abandon(scaleOut);

        assertThat(registry.getAbandonedScaleOuts(), contains(scaleOut));
    }

    @Test
    void theInstancesOfAFailedScaleOutOfATemplateThatKeepsThemAreKept(JenkinsRule j) {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        ScaleSetInstanceRegistry.PendingScaleOut scaleOut = registry.startScaleOut("azure", "linux", "vmss-rg",
                "agents", null, Set.of(), true);

        registry.abandon(scaleOut);
        registry.resolve(scaleOut, List.of(FIRST));

        assertThat(registry.getEntries().get(0).isKept(), is(true));
    }

    @Test
    void theInstancesOfAScaleOutCutShortByARestartAreKeptForATemplateThatKeepsThem(JenkinsRule j,
                                                                                  @TempDir File dir) {
        File file = new File(dir, "instances.xml");
        new ScaleSetInstanceRegistry(file).startScaleOut("azure", "linux", "vmss-rg", "agents", "set-1", Set.of(),
                true);

        ScaleSetInstanceRegistry restarted = new ScaleSetInstanceRegistry(file);
        restarted.resolve(restarted.getAbandonedScaleOuts().get(0), List.of(FIRST));

        assertThat(restarted.getEntries().get(0).isKept(), is(true));
    }

    @Test
    void theInstancesAScaleOutCutShortByARestartHadRegisteredAreKeptForATemplateThatKeepsThem(JenkinsRule j,
                                                                                              @TempDir File dir) {
        File file = new File(dir, "instances.xml");
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(file);
        ScaleSetInstanceRegistry.PendingScaleOut scaleOut = registry.startScaleOut("azure", "linux", "vmss-rg",
                "agents", "set-1", Set.of(), true);
        registry.register(scaleOut, List.of(FIRST));
        // a later scale out, which finished
        registry.register("azure", "linux", List.of(SECOND));

        ScaleSetInstanceRegistry restarted = new ScaleSetInstanceRegistry(file);
        restarted.resolve(restarted.getAbandonedScaleOuts().get(0), List.of(FIRST, SECOND));

        assertThat(restarted.getEntries().size(), is(2));
        assertThat(restarted.getEntries().get(0).isKept(), is(true));
        // only this scale out's instances are kept
        assertThat(restarted.getEntries().get(1).isKept(), is(false));
    }

    @Test
    void aFinishedScaleOutIsForgotten(JenkinsRule j) {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        ScaleSetInstanceRegistry.PendingScaleOut scaleOut = registry.startScaleOut("azure", "linux", "vmss-rg",
                "agents", null, Set.of(), false);

        registry.finish(scaleOut);
        registry.abandon(scaleOut);

        assertThat(registry.getAbandonedScaleOuts(), empty());
    }

    @Test
    void anInstanceHasNoAgentFromWhenItLostIt(JenkinsRule j) {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        registry.register("azure", "linux", List.of(FIRST));
        long created = registry.getEntries().get(0).getCreated();

        // one that never had an agent has had none since it was added
        assertThat(registry.noAgent(FIRST, created + 1000), is(created));
        registry.hasAgent(FIRST);
        assertThat(registry.noAgent(FIRST, created + 2000), is(created + 2000));
        assertThat(registry.noAgent(FIRST, created + 3000), is(created + 2000));
        registry.hasAgent(FIRST);
        assertThat(registry.noAgent(FIRST, created + 4000), is(created + 4000));
    }

    @Test
    void anUnreadableFileIsKeptRatherThanOverwritten(JenkinsRule j, @TempDir File dir) throws Exception {
        File file = new File(dir, "instances.xml");
        Files.writeString(file.toPath(), "<not-the-registry");

        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(file);
        registry.register("azure", "linux", List.of(FIRST));

        File[] aside = dir.listFiles((d, name) -> name.startsWith("instances.xml.unreadable-"));
        assertThat(aside.length, is(1));
        assertThat(Files.readString(aside[0].toPath()), is("<not-the-registry"));
        assertThat(new ScaleSetInstanceRegistry(file).getEntries().size(), is(1));
    }

    @Test
    void aScaleOutThatCannotBeRecordedIsRefused(JenkinsRule j, @TempDir File dir) throws Exception {
        File notADirectory = new File(dir, "file");
        Files.writeString(notADirectory.toPath(), "");
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(new File(notADirectory, "instances.xml"));

        assertThrows(UncheckedIOException.class, () -> registry.startScaleOut("azure", "linux", "vmss-rg", "agents",
                "set-1", Set.of("0"), false));

        assertThat(registry.countsByTemplate("azure"), is(Map.of()));
        assertThat(registry.getPendingScaleOuts(), empty());
    }
}
