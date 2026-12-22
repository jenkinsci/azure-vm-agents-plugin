package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.retry.NoRetryStrategy;
import com.microsoft.azure.vmagent.retry.RetryStrategy;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import com.microsoft.azure.vmagent.util.ExecutionEngine;
import hudson.model.Node;
import hudson.slaves.JNLPLauncher;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.mockito.MockedStatic;

/**
 * A clean up pass leaves an agent alone while its previous shutdown or deletion still runs.
 */
@WithJenkins
class CleanUpPassTest {

    private static AzureVMAgent agent(String name, AzureVMAgentTemplate template) throws Exception {
        return new AzureVMAgent(name, "linux", null, OperatingSystemTypes.LINUX, "/home/jenkins",
                1, Node.Mode.NORMAL, "linux", new JNLPLauncher(), new AzureVMCloudRetensionStrategy(30),
                name + ".example.com", "azure", null, null, null, null, null, true, false, null, 0, null, null, null,
                null, "JNLP", CleanUpAction.DEFAULT, null, "agents-rg", false, false, false, false, false, false,
                null, null, null, false, template);
    }

    @Test
    void aStoppedAgentThatCantBeStartedAgainForItsChangedTemplateIsDeleted(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("linux", null, null, null, null);
        template.setPublicIPPrefix("/subscriptions/sub/resourceGroups/net/providers/Microsoft.Network/"
                + "publicIPPrefixes/agents");
        AzureVMCloud cloud = new AzureVMCloud("azure", null, null);
        cloud.setVmTemplates(List.of(template));
        j.jenkins.clouds.add(cloud);
        // deployed before the template had the prefix, and stopped
        AzureVMAgent before = agent("linux-1", new AzureVMAgentTemplate("linux", null, null, null, null));
        AzureVMAgent current = agent("linux-2", template);
        for (AzureVMAgent agent : List.of(before, current)) {
            j.jenkins.addNode(agent);
            agent.blockCleanUpAction();
            agent.setEligibleForReuse(true);
        }

        // it would still count towards the template's virtual machines, and could keep it from deploying new ones
        assertThat(AzureVMAgentCleanUpTask.deleteIfItCantBeStartedAgain(before), is(true));
        assertThat(before.getCleanUpAction(), is(CleanUpAction.DELETE));
        assertThat(before.isEligibleForReuse(), is(false));

        assertThat(AzureVMAgentCleanUpTask.deleteIfItCantBeStartedAgain(current), is(false));
        assertThat(current.getCleanUpAction(), is(CleanUpAction.BLOCK));
        assertThat(current.isEligibleForReuse(), is(true));
    }

    @Test
    void anAgentStillBeingCleanedUpIsNotRemovedByTheNextPass(JenkinsRule j) throws Exception {
        // without a cloud its VM looks gone, so a pass that looked for it would remove the node
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("linux", null, null, null, null);
        AzureVMAgent agent = new AzureVMAgent("linux-1", "linux", null, OperatingSystemTypes.LINUX, "/home/jenkins",
                1, Node.Mode.NORMAL, "linux", new JNLPLauncher(), new AzureVMCloudRetensionStrategy(30),
                "linux-1.example.com", "azure", null, null, null, null, null, true, false, null, 0, null, null, null,
                null, "JNLP", CleanUpAction.DEFAULT, null, "agents-rg", false, false, false, false, false, false,
                null, null, null, false, template);
        ExecutionEngine engine = new ExecutionEngine();
        CountDownLatch release = new CountDownLatch(1);
        // before the node is added, so that the clean up Jenkins runs on its own doesn't remove it first either
        Future<Void> previous = AzureVMAgentCleanUpTask.submitOnce(engine, "linux-1", () -> {
            release.await();
            return null;
        }, new NoRetryStrategy());
        try {
            j.jenkins.addNode(agent);
            new AzureVMAgentCleanUpTask().cleanVMs(engine);

            assertThat(j.jenkins.getNode("linux-1"), notNullValue());
        } finally {
            release.countDown();
        }
        previous.get(10, TimeUnit.SECONDS);

        // once it finished, the next pass finds the VM gone and removes the node
        new AzureVMAgentCleanUpTask().cleanVMs(engine);
        assertThat(j.jenkins.getNode("linux-1"), nullValue());
    }

    @Test
    void anAgentIsQueuedOnceByPassesThatOverlapItsShutdown(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("linux", null, null, null, null);
        AzureVMAgent agent = new AzureVMAgent("linux-3", "linux", null, OperatingSystemTypes.LINUX, "/home/jenkins",
                1, Node.Mode.NORMAL, "linux", new JNLPLauncher(), new AzureVMCloudRetensionStrategy(30),
                "linux-3.example.com", "azure", null, null, null, null, null, true, false, null, 0, null, null, null,
                null, "JNLP", CleanUpAction.DEFAULT, null, "agents-rg", false, false, false, false, false, false,
                null, null, null, false, template);
        j.jenkins.addNode(agent);
        agent.setCleanUpAction(CleanUpAction.SHUTDOWN, Messages._Idle_Timeout_Shutdown());
        AtomicInteger queued = new AtomicInteger();
        ExecutionEngine engine = new ExecutionEngine() {
            @Override
            public <T> Future<T> executeAsync(Callable<T> task, RetryStrategy retryStrategy)
                    throws AzureCloudException {
                queued.incrementAndGet();
                return super.executeAsync(task, retryStrategy);
            }
        };

        try (MockedStatic<AzureVMManagementServiceDelegate> azure =
                     mockStatic(AzureVMManagementServiceDelegate.class, CALLS_REAL_METHODS)) {
            azure.when(() -> AzureVMManagementServiceDelegate.virtualMachineExists(agent)).thenReturn(true);
            // the shutdown waits for the agent's lock, which this thread holds through both passes
            synchronized (agent) {
                new AzureVMAgentCleanUpTask().cleanVMs(engine);
                assertThat(AzureVMAgentCleanUpTask.isBeingCleanedUp("linux-3"), is(true));
                new AzureVMAgentCleanUpTask().cleanVMs(engine);
            }
        }
        assertThat(queued.get(), is(1));

        for (int i = 0; i < 100 && AzureVMAgentCleanUpTask.isBeingCleanedUp("linux-3"); i++) {
            Thread.sleep(100);
        }
        assertThat(AzureVMAgentCleanUpTask.isBeingCleanedUp("linux-3"), is(false));
        assertThat(agent.isCleanUpBlocked(), is(true));
    }

    @Test
    void anAgentWhoseLaunchFailedIsLeftToProvisioning(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("linux", null, null, null, null);
        AzureVMAgent agent = new AzureVMAgent("linux-2", "linux", null, OperatingSystemTypes.LINUX, "/home/jenkins",
                1, Node.Mode.NORMAL, "linux", new JNLPLauncher(), new AzureVMCloudRetensionStrategy(30),
                "linux-2.example.com", "azure", null, null, null, null, null, true, false, null, 0, null, null, null,
                null, "JNLP", CleanUpAction.DEFAULT, null, "agents-rg", false, false, false, false, false, false,
                null, null, null, false, template);
        j.jenkins.addNode(agent);
        AzureVMCloud.PROVISIONING_AGENTS.add("linux-2");
        try {
            // what the SSH launcher does when it fails, before provisioning handles the failure
            agent.setCleanUpAction(CleanUpAction.DELETE, Messages._Agent_Failed_To_Connect());
            new AzureVMAgentCleanUpTask().cleanVMs(new ExecutionEngine());

            assertThat(j.jenkins.getNode("linux-2"), notNullValue());
        } finally {
            AzureVMCloud.PROVISIONING_AGENTS.remove("linux-2");
        }
    }
}
