package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import hudson.model.Computer;
import hudson.model.Label;
import hudson.model.Node;
import hudson.slaves.Cloud;
import hudson.slaves.NodeProvisioner;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.mockito.MockedStatic;

@WithJenkins
class TemplateFallbackTest {

    private static AzureVMAgentTemplate template(String name, String labels) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(name, null, null, null, null);
        template.setLabels(labels);
        template.retrieveTemplateProvisionStrategy().success();
        return template;
    }

    private static AzureVMCloud cloud(JenkinsRule j, AzureVMAgentTemplate... templates) {
        AzureVMCloud cloud = spy(new AzureVMCloud("azure", null, null));
        cloud.setVmTemplates(List.of(templates));
        // plans the agents, like the real deployment does before it completes
        doAnswer(invocation -> {
            List<NodeProvisioner.PlannedNode> planned = invocation.getArgument(1);
            for (int i = 0; i < (int) invocation.getArgument(0); i++) {
                planned.add(mock(NodeProvisioner.PlannedNode.class));
            }
            return null;
        }).when(cloud).doProvision(anyInt(), anyList(), any());
        return cloud;
    }

    private static Cloud.CloudState state(String label) {
        return new Cloud.CloudState(Label.get(label), 0);
    }

    @Test
    void templatesWithTheLabelAreListedInOrder(JenkinsRule j) {
        AzureVMAgentTemplate first = template("first", "linux");
        AzureVMAgentTemplate other = template("other", "windows");
        AzureVMAgentTemplate second = template("second", "linux large");
        AzureVMAgentTemplate exclusive = template("exclusive", "windows");
        exclusive.setUsageMode(Node.Mode.EXCLUSIVE);
        AzureVMCloud cloud = cloud(j, first, other, second, exclusive);

        assertThat(cloud.getAzureAgentTemplates(Label.get("linux")), contains(first, second));
        assertThat(cloud.getAzureAgentTemplates(null), contains(first, other, second));
        assertThat(cloud.getAzureAgentTemplate(Label.get("linux")), is(first));
    }

    @Test
    void disabledTemplateFallsBackToTheNext(JenkinsRule j) {
        AzureVMAgentTemplate first = template("first", "linux");
        first.setTemplateDisabled(true);
        AzureVMAgentTemplate second = template("second", "linux");
        AzureVMCloud cloud = cloud(j, first, second);

        assertThat(cloud.canProvision(state("linux")), is(true));
        cloud.provision(state("linux"), 1);

        verify(cloud, never()).doProvision(anyInt(), anyList(), eq(first));
        verify(cloud).doProvision(eq(1), anyList(), eq(second));

        second.setTemplateDisabled(true);
        assertThat(cloud.canProvision(state("linux")), is(false));
    }

    @Test
    void failedTemplateFallsBackToTheNext(JenkinsRule j) {
        AzureVMAgentTemplate first = template("first", "linux");
        // for example a deployment that failed, see CapacityFallbackTest for one that failed for lack of capacity
        first.handleTemplateProvisioningFailure("SkuNotAvailable", null);
        AzureVMAgentTemplate second = template("second", "linux");
        AzureVMCloud cloud = cloud(j, first, second);

        cloud.provision(state("linux"), 2);

        verify(cloud, never()).doProvision(anyInt(), anyList(), eq(first));
        verify(cloud).doProvision(eq(2), anyList(), eq(second));
    }

    @Test
    void fullTemplateFallsBackToTheNext(JenkinsRule j) {
        AzureVMAgentTemplate first = template("first", "linux");
        first.setMaxVirtualMachinesLimit(2);
        AzureVMAgentTemplate second = template("second", "linux");
        AzureVMCloud cloud = cloud(j, first, second);
        cloud.setCurrentVirtualMachineCount(Map.of("first", 2));

        cloud.provision(state("linux"), 1);

        verify(cloud, never()).doProvision(anyInt(), anyList(), eq(first));
        verify(cloud).doProvision(eq(1), anyList(), eq(second));
    }

    @Test
    void remainingWorkGoesToTheNextTemplate(JenkinsRule j) {
        AzureVMAgentTemplate first = template("first", "linux");
        first.setMaxVirtualMachinesLimit(3);
        AzureVMAgentTemplate second = template("second", "linux");
        AzureVMCloud cloud = cloud(j, first, second);
        cloud.setCurrentVirtualMachineCount(Map.of("first", 1));

        assertThat(cloud.provision(state("linux"), 5).size(), is(5));

        verify(cloud).doProvision(eq(2), anyList(), eq(first));
        verify(cloud).doProvision(eq(3), anyList(), eq(second));
    }

    @Test
    void firstTemplateIsUsedWhileItCanProvision(JenkinsRule j) {
        AzureVMAgentTemplate first = template("first", "linux");
        AzureVMAgentTemplate second = template("second", "linux");
        AzureVMCloud cloud = cloud(j, first, second);

        cloud.provision(state("linux"), 1);

        verify(cloud).doProvision(eq(1), anyList(), eq(first));
        verify(cloud, never()).doProvision(anyInt(), anyList(), eq(second));
    }

    private static AzureVMComputer stoppedComputer(String name, String labels, boolean eligibleForReuse) {
        AzureVMComputer computer = mock(AzureVMComputer.class);
        AzureVMAgent agent = mock(AzureVMAgent.class);
        when(computer.isOffline()).thenReturn(true);
        when(computer.getNode()).thenReturn(agent);
        when(agent.getNodeName()).thenReturn(name);
        when(agent.getLabelString()).thenReturn(labels);
        when(agent.getMode()).thenReturn(Node.Mode.NORMAL);
        when(agent.isEligibleForReuse()).thenReturn(eligibleForReuse);
        return computer;
    }

    @Test
    void templateAtItsMaximumCanStillStartItsStoppedAgents(JenkinsRule j) {
        AzureVMAgentTemplate template = template("only", "linux");
        List<Computer> stopped = List.of(stoppedComputer("only-1", "linux", true));
        AzureVMCloud cloud = new AzureVMCloud("azure", null, null);

        assertThat(cloud.hasReusableAgent(template, stopped), is(true));
        assertThat(cloud.hasReusableAgent(template, List.of(stoppedComputer("only-1", "linux", false))),
                is(false));
        assertThat(cloud.hasReusableAgent(template, List.of(stoppedComputer("w-1", "windows", true))),
                is(false));
    }

    @Test
    void templateAtItsMaximumStartsItsStoppedAgentInsteadOfDeploying(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template("only", "linux");
        template.setMaxVirtualMachinesLimit(1);
        AzureVMCloud cloud = cloud(j, template);
        cloud.setCurrentVirtualMachineCount(Map.of("only", 1));
        AzureVMComputer stopped = stoppedComputer("only-stopped", "linux", true);
        doReturn(List.of(stopped)).when(cloud).computers();

        assertThat(cloud.canProvision(state("linux")), is(true));
        Collection<NodeProvisioner.PlannedNode> planned;
        try (MockedStatic<AzureVMManagementServiceDelegate> azure =
                     mockStatic(AzureVMManagementServiceDelegate.class, CALLS_REAL_METHODS)) {
            azure.when(() -> AzureVMManagementServiceDelegate.virtualMachineExists(stopped.getNode())).thenReturn(true);
            planned = cloud.provision(state("linux"), 1);
        }

        assertThat(planned.stream().map(node -> node.displayName).toList(), contains("only-stopped"));
        verify(cloud, never()).doProvision(anyInt(), anyList(), any());
    }

    @Test
    void verifyingAFallbackKeepsTheVirtualMachinesPlannedFromTheTemplatesBeforeIt(JenkinsRule j) {
        AzureVMAgentTemplate first = template("first", "linux");
        first.setMaxVirtualMachinesLimit(1);
        AzureVMAgentTemplate second = new AzureVMAgentTemplate("second", null, null, null, null);
        second.setLabels("linux");
        AzureVMCloud cloud = cloud(j, first, second);
        cloud.setMaxVirtualMachinesLimit(3);

        try (MockedStatic<AzureVMCloudVerificationTask> verification = mockStatic(AzureVMCloudVerificationTask.class)) {
            // verifying refreshes the counts from Azure, where deployments that were just started aren't listed yet
            verification.when(() -> AzureVMCloudVerificationTask.verify("azure", "second")).then(invocation -> {
                cloud.setCurrentVirtualMachineCount(Map.of());
                second.retrieveTemplateProvisionStrategy().verifiedPass();
                return null;
            });

            cloud.provision(state("linux"), 4);
        }

        verify(cloud).doProvision(eq(1), anyList(), eq(first));
        verify(cloud).doProvision(eq(2), anyList(), eq(second));
    }

    @Test
    void agentBeingStartedIsNotPlannedAgain(JenkinsRule j) {
        List<NodeProvisioner.PlannedNode> planned = List.of(
                new NodeProvisioner.PlannedNode("first-1", new CompletableFuture<>(), 1));

        assertThat(AzureVMCloud.isPlanned(planned, "first-1"), is(true));
        assertThat(AzureVMCloud.isPlanned(planned, "first-2"), is(false));
    }
}
