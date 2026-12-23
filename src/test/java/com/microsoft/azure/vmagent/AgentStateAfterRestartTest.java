package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import hudson.model.Node;
import hudson.slaves.JNLPLauncher;
import jenkins.model.Jenkins;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * An agent shut down when idle must still be known as stopped, and reusable, after Jenkins restarts.
 */
@WithJenkins
class AgentStateAfterRestartTest {

    private static AzureVMAgent agent(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("linux", null, null, null, null);
        AzureVMAgent agent = new AzureVMAgent("linux-1", "linux", null, OperatingSystemTypes.LINUX, "/home/jenkins",
                1, Node.Mode.NORMAL, "linux", new JNLPLauncher(), new AzureVMCloudRetensionStrategy(30),
                "linux-1.example.com", "azure", null, null, null, null, null, true, false, null, 0, null, null, null,
                null, "JNLP", CleanUpAction.DEFAULT, null, "agents-rg", false, false, false, false, false, false,
                null, null, null, false, template);
        j.jenkins.addNode(agent);
        return agent;
    }

    private static AzureVMAgent restart(JenkinsRule j) {
        return (AzureVMAgent) Jenkins.XSTREAM2.fromXML(j.jenkins.getRootDir().toPath()
                .resolve(Path.of("nodes", "linux-1", "config.xml")).toFile());
    }

    @Test
    void stoppedAgentIsStillReusableAfterARestart(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j);
        // what shutdown() does once the VM is stopped
        agent.setCleanUpAction(CleanUpAction.SHUTDOWN, Messages._Idle_Timeout_Shutdown());
        agent.setEligibleForReuse(true);

        AzureVMAgent reloaded = restart(j);

        assertThat(reloaded.isEligibleForReuse(), is(true));
        assertThat(reloaded.getCleanUpAction(), is(CleanUpAction.SHUTDOWN));
    }

    @Test
    void anAgentStoppedByThePostBuildActionIsKeptAfterARestart(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("linux", null, null, null, null);
        // a template that deletes idle agents
        AzureVMAgent agent = new AzureVMAgent("linux-1", "linux", null, OperatingSystemTypes.LINUX, "/home/jenkins",
                1, Node.Mode.NORMAL, "linux", new JNLPLauncher(), new AzureVMCloudRetensionStrategy(30),
                "linux-1.example.com", "azure", null, null, null, null, null, false, false, null, 0, null, null, null,
                null, "JNLP", CleanUpAction.DEFAULT, null, "agents-rg", false, false, false, false, false, false,
                null, null, null, false, template);
        j.jenkins.addNode(agent);
        // stopped by the shutdown post-build action
        agent.blockCleanUpAction();
        agent.setEligibleForReuse(true);

        AzureVMAgent reloaded = restart(j);

        assertThat(reloaded.getCleanUpAction(), is(CleanUpAction.SHUTDOWN));
    }

    @Test
    void anAgentAzureDidNotStopIsNotTakenForAStoppedOne(JenkinsRule j) throws Exception {
        AzureVMAgent agent = spy(agent(j));
        AzureVMManagementServiceDelegate delegate = mock(AzureVMManagementServiceDelegate.class);
        doReturn(delegate).when(agent).getServiceDelegate();
        doReturn(mock(AzureVMComputer.class)).when(agent).getComputer();
        doThrow(AzureCloudException.create("deallocation failed")).when(delegate).shutdownVirtualMachine(agent);

        assertThrows(AzureCloudException.class, () -> agent.shutdown(Messages._Idle_Timeout_Shutdown()));

        assertThat(agent.isEligibleForReuse(), is(false));
    }

    @Test
    void anAgentWhoseInitScriptARestartCutShortIsDeleted(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j);
        // what provisioning a scale set agent does while its init script runs
        agent.blockCleanUpAction();
        agent.setInitializing(true);

        AzureVMAgent reloaded = restart(j);

        assertThat(reloaded.isRetired(), is(true));
        assertThat(reloaded.getCleanUpAction(), is(CleanUpAction.DELETE));

        // and one whose script finished is kept
        agent.setInitializing(false);
        assertThat(restart(j).isRetired(), is(false));
    }

    @Test
    void aBlockedCleanUpIsNotKeptAfterARestart(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j);
        // what the idle timeout does: block the clean up while the VM is stopped, which saves the agent
        agent.blockCleanUpAction();
        agent.setEligibleForReuse(true);

        AzureVMAgent reloaded = restart(j);

        assertThat(reloaded.isCleanUpBlocked(), is(false));
        assertThat(reloaded.getCleanUpAction(), is(CleanUpAction.SHUTDOWN));
    }

    @Test
    void aStoppedAgentIsNotStoppedAgainAfterARestart(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j);
        agent.getTemplate().setShutdownOnIdle(true);
        agent.blockCleanUpAction();
        agent.setEligibleForReuse(true);

        AzureVMAgent reloaded = restart(j);

        assertThat(AzureVMCloudBaseRetentionStrategy.needsShutdownAfterRestart(reloaded), is(false));
        reloaded.setEligibleForReuse(false);
        assertThat(AzureVMCloudBaseRetentionStrategy.needsShutdownAfterRestart(reloaded), is(true));
    }

    @Test
    void anAgentRestartedWhileItsVMStartsIsStoppedAgain(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j);
        agent.getTemplate().setShutdownOnIdle(true);
        agent.setEligibleForReuse(true);

        // in the order the reuse of a stopped agent does it: kept from clean up while its VM starts
        agent.blockCleanUpAction();
        agent.setEligibleForReuse(false);
        assertThat(agent.isCleanUpBlocked(), is(true));
        AzureVMAgent reloaded = restart(j);

        assertThat(reloaded.getCleanUpAction(), is(CleanUpAction.SHUTDOWN));
        assertThat(AzureVMCloudBaseRetentionStrategy.needsShutdownAfterRestart(reloaded), is(true));
    }

    @Test
    void anAgentBeingStartedAgainIsNotShutDown(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j);
        AzureVMCloud.STARTING_AGENTS.add(agent.getNodeName());
        try {
            // what the clean up task does for an agent it found waiting to be stopped
            agent.shutdown(Messages._Idle_Timeout_Shutdown());
        } finally {
            AzureVMCloud.STARTING_AGENTS.remove(agent.getNodeName());
        }

        assertThat(agent.toComputer().isAcceptingTasks(), is(true));
        assertThat(agent.isEligibleForReuse(), is(false));
    }

    @Test
    void anAgentBeingStartedAgainIsNotBlockedFromTheCleanUp(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j);
        agent.setCleanUpAction(CleanUpAction.SHUTDOWN, Messages._Idle_Timeout_Shutdown());
        AzureVMCloud.STARTING_AGENTS.add(agent.getNodeName());
        try {
            // starting it again finishes, before the clean up task, which found it waiting to be stopped, gets to it
            agent.clearCleanUpAction();
            agent.shutdownAndBlockCleanUp(Messages._Idle_Timeout_Shutdown());
        } finally {
            AzureVMCloud.STARTING_AGENTS.remove(agent.getNodeName());
        }

        // left to the clean up, which deals with it when it goes offline or is evicted
        assertThat(agent.getCleanUpAction(), is(not(CleanUpAction.BLOCK)));
        assertThat(agent.isEligibleForReuse(), is(false));
    }

    @Test
    void startedAgentIsNoLongerReusableAfterARestart(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j);
        agent.setCleanUpAction(CleanUpAction.SHUTDOWN, Messages._Idle_Timeout_Shutdown());
        agent.setEligibleForReuse(true);

        // what starting a stopped agent again does
        agent.clearCleanUpAction();
        agent.setEligibleForReuse(false);
        AzureVMAgent reloaded = restart(j);

        assertThat(reloaded.isEligibleForReuse(), is(false));
        assertThat(reloaded.getCleanUpAction(), is(CleanUpAction.SHUTDOWN));
        assertThat(reloaded.getCleanUpReason() == null, is(true));
    }

    @Test
    void agentSetForDeletionIsStillDeletedAfterARestart(JenkinsRule j) throws Exception {
        agent(j).setCleanUpAction(CleanUpAction.DELETE, Messages._Build_Action_Delete_Agent());

        assertThat(restart(j).getCleanUpAction(), is(CleanUpAction.DELETE));
    }

    @Test
    void anAgentStartedAgainForgetsWhyItWasStoppedAfterARestart(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j);
        agent.setCleanUpAction(CleanUpAction.SHUTDOWN, Messages._Idle_Timeout_Shutdown());
        agent.setEligibleForReuse(true);

        // in the order the reuse of a stopped agent does it: the action stays SHUTDOWN, only the reason goes
        agent.setEligibleForReuse(false);
        agent.clearCleanUpAction();
        AzureVMAgent reloaded = restart(j);

        assertThat(reloaded.getCleanUpAction(), is(CleanUpAction.SHUTDOWN));
        assertThat(reloaded.getCleanUpReason() == null, is(true));
    }

    @Test
    void anAgentBeingDeletedIsStillDeletedAfterARestart(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j);
        agent.getTemplate().setShutdownOnIdle(true);
        // what deleting an idle pool agent or an evicted spot agent does
        agent.retire(Messages._Idle_Timeout_Delete());
        agent.blockCleanUpAction();
        // saved while blocked, as the node may be by anything else that saves it
        j.jenkins.updateNode(agent);

        AzureVMAgent reloaded = restart(j);

        assertThat(reloaded.getCleanUpAction(), is(CleanUpAction.DELETE));
        assertThat(AzureVMCloudBaseRetentionStrategy.needsShutdownAfterRestart(reloaded), is(false));
    }

    @Test
    void anAgentSetForDeletionIsNotStoppedAfterARestart(JenkinsRule j) throws Exception {
        AzureVMAgent agent = agent(j);
        agent.getTemplate().setShutdownOnIdle(true);
        // what a failed reuse saves
        agent.setCleanUpAction(CleanUpAction.DELETE, Messages._Build_Action_Delete_Agent());
        agent.setEligibleForReuse(false);

        assertThat(AzureVMCloudBaseRetentionStrategy.needsShutdownAfterRestart(restart(j)), is(false));
    }
}
