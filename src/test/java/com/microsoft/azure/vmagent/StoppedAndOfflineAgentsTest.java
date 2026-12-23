package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.microsoft.azure.vmagent.schedule.AgentSchedule;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import hudson.model.Computer;
import hudson.model.Node;
import hudson.slaves.NodeProvisioner;
import hudson.slaves.OfflineCause;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import com.microsoft.azure.vmagent.security.ConfidentialVM;

@WithJenkins
class StoppedAndOfflineAgentsTest {

    @AfterEach
    void forgetStartingAgents() {
        AzureVMCloud.STARTING_AGENTS.clear();
    }

    private static AzureVMAgentTemplate template() {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", null, null, null, null);
        template.setLabels("linux");
        return template;
    }

    private static AzureVMComputer computer(String name, AzureVMAgentTemplate template) {
        AzureVMComputer computer = mock(AzureVMComputer.class);
        AzureVMAgent agent = mock(AzureVMAgent.class);
        when(computer.getNode()).thenReturn(agent);
        when(computer.getName()).thenReturn(name);
        when(agent.getNodeName()).thenReturn(name);
        when(agent.getCloudName()).thenReturn("azure");
        when(agent.getTemplate()).thenReturn(template);
        when(agent.getLabelString()).thenReturn("linux");
        when(agent.getMode()).thenReturn(Node.Mode.NORMAL);
        return computer;
    }

    private static AzureVMComputer stopped(String name, AzureVMAgentTemplate template) {
        AzureVMComputer computer = computer(name, template);
        when(computer.isOffline()).thenReturn(true);
        when(computer.getNode().isEligibleForReuse()).thenReturn(true);
        return computer;
    }

    private static AzureVMComputer userOffline(AzureVMComputer computer) {
        when(computer.isOffline()).thenReturn(true);
        when(computer.isAcceptingTasks()).thenReturn(true);
        when(computer.isSetOfflineByUser()).thenReturn(true);
        when(computer.getOfflineCause()).thenReturn(new OfflineCause.UserCause(null, "investigating"));
        return computer;
    }

    private static AzureVMCloud cloud(AzureVMAgentTemplate template, Computer... computers) {
        AzureVMCloud cloud = spy(new AzureVMCloud("azure", null, null));
        cloud.setVmTemplates(List.of(template));
        doReturn(List.of(computers)).when(cloud).computers();
        return cloud;
    }

    @Test
    void stoppedAgentAUserTookOfflineIsNotStarted(JenkinsRule j) {
        AzureVMAgentTemplate template = template();
        AzureVMComputer computer = userOffline(stopped("pool-1", template));
        AzureVMCloud cloud = cloud(template, computer);
        List<NodeProvisioner.PlannedNode> planned = new ArrayList<>();

        try (MockedStatic<AzureVMManagementServiceDelegate> azure =
                     mockStatic(AzureVMManagementServiceDelegate.class, CALLS_REAL_METHODS)) {
            azure.when(() -> AzureVMManagementServiceDelegate.virtualMachineExists(computer.getNode()))
                    .thenReturn(true);
            assertThat(cloud.reuseStoppedAgents(template, 1, planned), is(1));
        }
        assertThat(planned, is(empty()));
    }

    @Test
    void aStoppedAgentWithAnotherPublicIPPrefixIsNotStarted(JenkinsRule j) {
        String prefix = "/subscriptions/sub/resourceGroups/net/providers/Microsoft.Network/publicIPPrefixes/";
        AzureVMAgentTemplate deployedWith = template();
        deployedWith.setPublicIPPrefix(prefix + "old");
        AzureVMAgentTemplate template = template();
        template.setPublicIPPrefix(prefix + "agents");
        AzureVMCloud cloud = cloud(template, stopped("pool-1", deployedWith), stopped("pool-2", template()));
        List<NodeProvisioner.PlannedNode> planned = new ArrayList<>();

        try (MockedStatic<AzureVMManagementServiceDelegate> azure =
                     mockStatic(AzureVMManagementServiceDelegate.class, CALLS_REAL_METHODS)) {
            assertThat(cloud.reuseStoppedAgents(template, 1, planned), is(1));
            azure.verifyNoInteractions();
        }
        assertThat(planned, is(empty()));
    }

    @Test
    void aStoppedAgentWhoseDisksAreNotEncryptedWithItsTemplatesSetIsNotStarted(JenkinsRule j) {
        AzureVMAgentTemplate template = template();
        template.setDiskEncryptionSetId("/subscriptions/sub/resourceGroups/keys/providers/"
                + "Microsoft.Compute/diskEncryptionSets/agents");
        AzureVMCloud cloud = cloud(template, stopped("pool-1", template()));
        List<NodeProvisioner.PlannedNode> planned = new ArrayList<>();

        try (MockedStatic<AzureVMManagementServiceDelegate> azure =
                     mockStatic(AzureVMManagementServiceDelegate.class, CALLS_REAL_METHODS)) {
            assertThat(cloud.reuseStoppedAgents(template, 1, planned), is(1));
            azure.verifyNoInteractions();
        }
        assertThat(planned, is(empty()));
    }

    @Test
    void aStoppedAgentThatIsLessConfidentialThanItsTemplateIsNotStarted(JenkinsRule j) {
        AzureVMAgentTemplate deployedWith = template();
        ConfidentialVM guestStateOnly = new ConfidentialVM();
        guestStateOnly.setSecurityEncryptionType(ConfidentialVM.VM_GUEST_STATE_ONLY);
        deployedWith.setSecurityType(guestStateOnly);
        AzureVMAgentTemplate template = template();
        ConfidentialVM encryptedDisk = new ConfidentialVM();
        encryptedDisk.setSecurityEncryptionType(ConfidentialVM.DISK_WITH_VM_GUEST_STATE);
        template.setSecurityType(encryptedDisk);
        AzureVMAgentTemplate plain = template();
        AzureVMCloud cloud = cloud(template, stopped("pool-1", deployedWith), stopped("pool-2", plain));
        List<NodeProvisioner.PlannedNode> planned = new ArrayList<>();

        try (MockedStatic<AzureVMManagementServiceDelegate> azure =
                     mockStatic(AzureVMManagementServiceDelegate.class, CALLS_REAL_METHODS)) {
            assertThat(cloud.reuseStoppedAgents(template, 1, planned), is(1));
            azure.verifyNoInteractions();
        }
        assertThat(planned, is(empty()));
    }

    @Test
    void aStoppedAgentOfATemplateWithoutCapacityIsNotStartedForItsFallback(JenkinsRule j) {
        AzureVMAgentTemplate heldBack = template();
        heldBack.retrieveTemplateProvisionStrategy().noCapacity();
        AzureVMAgentTemplate fallback = new AzureVMAgentTemplate("fallback", null, null, null, null);
        fallback.setLabels("linux");
        AzureVMComputer computer = stopped("pool-1", heldBack);
        AzureVMCloud cloud = cloud(heldBack, computer);
        cloud.setVmTemplates(List.of(heldBack, fallback));
        when(computer.getNode().getCloud()).thenReturn(cloud);
        List<NodeProvisioner.PlannedNode> planned = new ArrayList<>();

        try (MockedStatic<AzureVMManagementServiceDelegate> azure =
                     mockStatic(AzureVMManagementServiceDelegate.class, CALLS_REAL_METHODS)) {
            assertThat(cloud.reuseStoppedAgents(fallback, 1, planned), is(1));
            assertThat(cloud.hasReusableAgent(fallback, cloud.computers()), is(false));
            azure.verifyNoInteractions();
        }
        assertThat(planned, is(empty()));
    }

    @Test
    void whetherAStoppedAgentIsHeldBackIsDecidedByItsOwnCloud(JenkinsRule j) {
        // held back in its own cloud, so not started for another cloud's template, which has no template of its name
        AzureVMAgentTemplate heldBack = template();
        heldBack.retrieveTemplateProvisionStrategy().noCapacity();
        AzureVMAgentTemplate other = new AzureVMAgentTemplate("other", null, null, null, null);
        other.setLabels("linux");
        AzureVMComputer computer = stopped("pool-1", heldBack);
        AzureVMCloud owner = new AzureVMCloud("owner", null, null);
        owner.setVmTemplates(List.of(heldBack));
        when(computer.getNode().getCloud()).thenReturn(owner);
        AzureVMCloud cloud = cloud(other, computer);
        assertThat(cloud.hasReusableAgent(other, cloud.computers()), is(false));

        // and not held back for another cloud's template of the same name that is
        AzureVMAgentTemplate sameName = template();
        sameName.retrieveTemplateProvisionStrategy().noCapacity();
        AzureVMComputer available = stopped("pool-2", template());
        AzureVMCloud availableOwner = new AzureVMCloud("available", null, null);
        availableOwner.setVmTemplates(List.of(template()));
        when(available.getNode().getCloud()).thenReturn(availableOwner);
        AzureVMCloud elsewhere = cloud(sameName, available);
        assertThat(elsewhere.hasReusableAgent(other, elsewhere.computers()), is(true));
    }

    @Test
    void agentIsClaimedBeforeItsVirtualMachineIsLookedUp(JenkinsRule j) {
        AzureVMAgentTemplate template = template();
        AzureVMComputer computer = stopped("pool-1", template);
        AzureVMCloud cloud = cloud(template, computer);
        List<NodeProvisioner.PlannedNode> planned = new ArrayList<>();

        try (MockedStatic<AzureVMManagementServiceDelegate> azure =
                     mockStatic(AzureVMManagementServiceDelegate.class, CALLS_REAL_METHODS)) {
            // another provisioning run claims the agent while this one looks for its VM
            azure.when(() -> AzureVMManagementServiceDelegate.virtualMachineExists(computer.getNode()))
                    .then(invocation -> {
                        assertThat(AzureVMCloud.STARTING_AGENTS.add("pool-1"), is(false));
                        return false;
                    });
            assertThat(cloud.reuseStoppedAgents(template, 1, planned), is(1));
        }
        // the VM is gone, so the claim is released
        assertThat(AzureVMCloud.STARTING_AGENTS.contains("pool-1"), is(false));
        assertThat(planned, is(empty()));
    }

    @Test
    void agentThatCouldNotBeStartedIsDeleted(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template();
        AzureVMComputer computer = stopped("pool-1", template);
        AzureVMCloud cloud = cloud(template, computer);
        AzureVMManagementServiceDelegate delegate = mock(AzureVMManagementServiceDelegate.class);
        doThrow(new IllegalStateException("allocation failed")).when(delegate).startVirtualMachine(any());
        doReturn(delegate).when(cloud).getServiceDelegate();
        List<NodeProvisioner.PlannedNode> planned = new ArrayList<>();

        try (MockedStatic<AzureVMManagementServiceDelegate> azure =
                     mockStatic(AzureVMManagementServiceDelegate.class, CALLS_REAL_METHODS)) {
            azure.when(() -> AzureVMManagementServiceDelegate.virtualMachineExists(computer.getNode()))
                    .thenReturn(true);
            assertThat(cloud.reuseStoppedAgents(template, 1, planned), is(0));
        }
        assertThrows(ExecutionException.class, () -> planned.get(0).future.get());

        verify(computer.getNode()).setCleanUpAction(eq(CleanUpAction.DELETE), any());
    }

    @Test
    void agentIsNoLongerReusableBeforeItsVirtualMachineIsStarted(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template();
        AzureVMComputer computer = stopped("pool-1", template);
        AzureVMCloud cloud = cloud(template, computer);
        AzureVMManagementServiceDelegate delegate = mock(AzureVMManagementServiceDelegate.class);
        doThrow(new IllegalStateException("stopped here")).when(delegate).startVirtualMachine(any());
        doReturn(delegate).when(cloud).getServiceDelegate();
        List<NodeProvisioner.PlannedNode> planned = new ArrayList<>();

        try (MockedStatic<AzureVMManagementServiceDelegate> azure =
                     mockStatic(AzureVMManagementServiceDelegate.class, CALLS_REAL_METHODS)) {
            azure.when(() -> AzureVMManagementServiceDelegate.virtualMachineExists(computer.getNode()))
                    .thenReturn(true);
            cloud.reuseStoppedAgents(template, 1, planned);
        }
        assertThrows(ExecutionException.class, () -> planned.get(0).future.get());

        // saved before the VM runs, so that a restart while it starts stops it again rather than leaving it running
        InOrder order = inOrder(computer.getNode(), delegate);
        order.verify(computer.getNode()).setEligibleForReuse(false);
        order.verify(delegate).startVirtualMachine(computer.getNode());
    }

    @Test
    void agentBeingStartedCountsAlthoughItDoesNotAcceptBuildsYet(JenkinsRule j) {
        AzureVMComputer computer = stopped("pool-1", template());
        // shutting down stops it accepting builds until it is connected again
        when(computer.isAcceptingTasks()).thenReturn(false);
        assertThat(AzureVMCloudBaseRetentionStrategy.isUsable(computer), is(false));

        AzureVMCloud.STARTING_AGENTS.add("pool-1");
        assertThat(AzureVMCloudBaseRetentionStrategy.isUsable(computer), is(true));
    }

    @Test
    void spareAUserTookOfflineIsNotRetired(JenkinsRule j) {
        AzureVMCloudOnceRetentionStrategy strategy = spy(new AzureVMCloudOnceRetentionStrategy());
        strategy.setSchedules(List.of(new AgentSchedule(1, null, null)));
        AzureVMComputer computer = userOffline(computer("pool-1", template()));
        when(computer.isIdle()).thenReturn(true);
        // never connected, idle for long
        when(computer.getIdleStartMilliseconds()).thenReturn(0L);
        when(computer.getConnectTime()).thenReturn(0L);

        try (MockedStatic<AzureVMCloudOnceRetentionStrategy> spares =
                     mockStatic(AzureVMCloudOnceRetentionStrategy.class, CALLS_REAL_METHODS)) {
            // other spares are more than the minimum
            spares.when(() -> AzureVMCloudOnceRetentionStrategy.countSpares(anyString(), any())).thenReturn(3);
            strategy.check(computer);
        }

        verify(strategy, never()).done(any(AzureVMComputer.class));
    }

    @Test
    void poolKeepsItsHealthyAgentNextToOneAUserTookOffline(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template();
        AzureVMComputer healthy = computer("pool-1", template);
        when(healthy.isAcceptingTasks()).thenReturn(true);
        when(healthy.isIdle()).thenReturn(true);
        when(healthy.getIdleStartMilliseconds()).thenReturn(0L);
        AzureVMComputer offline = userOffline(computer("pool-2", template));
        Computer[] computers = {healthy, offline};

        try (MockedStatic<AzureVMCloudBaseRetentionStrategy> agents =
                     mockStatic(AzureVMCloudBaseRetentionStrategy.class, CALLS_REAL_METHODS)) {
            agents.when(() -> AzureVMCloudBaseRetentionStrategy.countAgents(anyString(), any(), any()))
                    .then(invocation -> AzureVMCloudBaseRetentionStrategy.countAgents(invocation.getArgument(0),
                            invocation.getArgument(1), invocation.getArgument(2), computers));
            AzureVMCloudPoolRetentionStrategy.checkPoolSizeAndDelete(healthy, 1, Integer.MAX_VALUE, 1);
            AzureVMCloudPoolRetentionStrategy.checkPoolSizeAndDelete(offline, 1, Integer.MAX_VALUE, 1);
        }

        verify(healthy.getNode(), never()).deprovision(any());
        verify(offline.getNode(), never()).deprovision(any());
    }
}
