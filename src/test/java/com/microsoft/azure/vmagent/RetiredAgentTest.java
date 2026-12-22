package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;

import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import hudson.model.Node;
import hudson.slaves.JNLPLauncher;
import jenkins.model.Jenkins;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class RetiredAgentTest {

    private static AzureVMAgent agent(JenkinsRule j, boolean shutdownOnIdle) throws Exception {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", null, null, null, null);
        AzureVMAgent agent = new AzureVMAgent("pool-1", "pool", null, OperatingSystemTypes.LINUX, "/home/jenkins",
                2, Node.Mode.NORMAL, "linux", new JNLPLauncher(), new AzureVMCloudRetensionStrategy(30), "pool-1.example.com",
                "azure", null, null, null, null, null, shutdownOnIdle, false, null, 0, null, null, null, null,
                "JNLP", CleanUpAction.DEFAULT, null, "agents-rg", false, false, false, false, false, false, null,
                null, null, false, template);
        j.jenkins.addNode(agent);
        return agent;
    }

    @Test
    void usesAreSavedSoThatARestartKeepsCountingFromThem(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j, false);

        agent.countUse();
        agent.countUse();

        String saved = Files.readString(j.jenkins.getRootDir().toPath().resolve(Path.of("nodes", "pool-1",
                "config.xml")), StandardCharsets.UTF_8);
        assertThat(saved, containsString("<uses>2</uses>"));
    }

    @Test
    void retiredAgentIsDeletedWhateverElseSetsItsCleanUp(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j, true);
        AzureVMComputer computer = (AzureVMComputer) agent.toComputer();

        agent.retire(Messages._Max_Uses_Reached(2));

        assertThat(computer.isAcceptingTasks(), is(false));
        // for example single use pool agents that are shut down when idle, or the shutdown post-build action
        agent.setCleanUpAction(CleanUpAction.SHUTDOWN, Messages._Build_Action_Shutdown_Agent());
        assertThat(agent.getCleanUpAction(), is(CleanUpAction.DELETE));
        // for example an agent that connects again
        agent.clearCleanUpAction();
        assertThat(agent.getCleanUpAction(), is(CleanUpAction.DELETE));
        agent.setEligibleForReuse(true);
        assertThat(agent.isEligibleForReuse(), is(false));
        // the cleanup task blocks an agent while it deletes it
        agent.blockCleanUpAction();
        assertThat(agent.isCleanUpBlocked(), is(true));
    }

    @Test
    void retiredAgentStillDoesNotAcceptBuildsAfterARestart(JenkinsRule j) throws Exception {
        agent(j, false).retire(Messages._Max_Uses_Reached(2));

        AzureVMAgent reloaded = (AzureVMAgent) Jenkins.XSTREAM2.fromXML(j.jenkins.getRootDir().toPath()
                .resolve(Path.of("nodes", "pool-1", "config.xml")).toFile());
        j.jenkins.removeNode(j.jenkins.getNode("pool-1"));
        j.jenkins.addNode(reloaded);

        assertThat(reloaded.isRetired(), is(true));
        assertThat(reloaded.toComputer().isAcceptingTasks(), is(false));
    }
}
