package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.microsoft.azure.vmagent.retry.NoRetryStrategy;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import com.microsoft.azure.vmagent.util.ExecutionEngine;
import hudson.model.Node;
import hudson.slaves.JNLPLauncher;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * A clean up pass leaves an agent alone while its previous shutdown or deletion still runs.
 */
@WithJenkins
class CleanUpPassTest {

    @Test
    void anAgentStillBeingCleanedUpIsNotRemovedByTheNextPass(JenkinsRule j) throws Exception {
        // without a cloud its VM looks gone, so a pass that looked for it would remove the node
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("linux", null, null, null, null);
        AzureVMAgent agent = new AzureVMAgent("linux-1", "linux", null, OperatingSystemTypes.LINUX, "/home/jenkins",
                1, Node.Mode.NORMAL, "linux", new JNLPLauncher(), new AzureVMCloudRetensionStrategy(30),
                "linux-1.example.com", "azure", null, null, null, null, null, true, false, null, 0, null, null, null,
                null, "JNLP", CleanUpAction.DEFAULT, null, "agents-rg", false, false, false, false, false, false,
                null, null, null, false, template);
        j.jenkins.addNode(agent);
        ExecutionEngine engine = new ExecutionEngine();
        CountDownLatch release = new CountDownLatch(1);
        Future<Void> previous = AzureVMAgentCleanUpTask.submitOnce(engine, "linux-1", () -> {
            release.await();
            return null;
        }, new NoRetryStrategy());
        try {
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
}
