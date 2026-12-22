package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.azure.core.http.rest.PagedFlux;
import com.azure.core.http.rest.PagedIterable;
import com.azure.core.http.rest.PagedResponseBase;
import com.azure.core.management.exception.ManagementError;
import com.azure.core.management.exception.ManagementException;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.ComputeManager;
import com.azure.resourcemanager.compute.fluent.ComputeManagementClient;
import com.azure.resourcemanager.compute.fluent.VirtualMachineScaleSetsClient;
import com.azure.resourcemanager.compute.fluent.models.VirtualMachineScaleSetInner;
import com.azure.resourcemanager.compute.models.InstanceViewStatus;
import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.azure.resourcemanager.compute.models.RunCommandInput;
import com.azure.resourcemanager.compute.models.RunCommandResult;
import com.azure.resourcemanager.compute.models.Sku;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSet;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSetVM;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSets;
import com.microsoft.azure.vmagent.initscript.InlineInitScript;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.launcher.AzureInboundLauncher;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.remote.AzureVMAgentSSHLauncher;
import com.microsoft.azure.vmagent.resources.ExistingResourceGroup;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstance;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstanceRegistry;
import com.microsoft.azure.vmagent.scaleset.ScaleSetService;
import com.microsoft.azure.vmagent.scaleset.UniformScaleSet;
import hudson.slaves.JNLPLauncher;
import hudson.slaves.NodeProvisioner.PlannedNode;
    }

    @Test
import hudson.slaves.NodeProvisioner;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import jenkins.slaves.JnlpAgentReceiver;
import org.jenkinsci.plugins.cloudstats.ProvisioningActivity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

/**
 * Provisioning the agents of a template from its scale set, against a mocked Azure.
 */
@WithJenkins
class ScaleSetProvisionerTest {

    private AzureResourceManager azure;
    private VirtualMachineScaleSet scaleSet;
    private VirtualMachineScaleSetsClient scaleSets;
    private AzureVMCloud cloud;
    private AzureVMAgentTemplate template;
    private ScaleSetInstanceRegistry registry;
    private JenkinsRule j;

    @BeforeEach
    void setUp(JenkinsRule j) {
        this.j = j;
        azure = mock(AzureResourceManager.class, RETURNS_DEEP_STUBS);
        scaleSet = mock(VirtualMachineScaleSet.class, RETURNS_DEEP_STUBS);
        when(azure.virtualMachineScaleSets().getByResourceGroup("vmss-rg", "agents")).thenReturn(scaleSet);
        ComputeManager manager = mock(ComputeManager.class);
        ComputeManagementClient client = mock(ComputeManagementClient.class);
        scaleSets = mock(VirtualMachineScaleSetsClient.class);
        when(azure.virtualMachineScaleSets().manager()).thenReturn(manager);
        when(manager.serviceClient()).thenReturn(client);
        when(client.getVirtualMachineScaleSets()).thenReturn(scaleSets);
        when(scaleSet.innerModel().sku()).thenReturn(new Sku().withName("Standard_D2s_v5").withCapacity(1L));

        cloud = spy(new AzureVMCloud("azure", "azure-cred", new ExistingResourceGroup("agents-rg")));
        doReturn(AzureVMManagementServiceDelegate.getInstance(azure, "azure-cred")).when(cloud).getServiceDelegate();
        template = new AzureVMAgentTemplate("vmss", null, null, "admin", null);
        UniformScaleSet reference = new UniformScaleSet("agents");
        reference.setResourceGroup("vmss-rg");
        template.setScaleSet(reference);
        template.setLauncher(new AzureInboundLauncher());
        template.setInitScript(new InlineInitScript("echo started"));
        template.setShutdownOnIdle(true);
        cloud.setVmTemplates(List.of(template));
        registry = new ScaleSetInstanceRegistry(null);
    }

    private static VirtualMachineScaleSetVM vm(String instanceId) {
        VirtualMachineScaleSetVM vm = mock(VirtualMachineScaleSetVM.class);
        when(vm.instanceId()).thenReturn(instanceId);
        return vm;
    }

    private static PagedIterable<VirtualMachineScaleSetVM> instances(String... ids) {
        List<VirtualMachineScaleSetVM> vms = Arrays.stream(ids).map(ScaleSetProvisionerTest::vm).toList();
        return new PagedIterable<>(new PagedFlux<>(() -> Mono.just(
                new PagedResponseBase<Void, VirtualMachineScaleSetVM>(null, 200, null, vms, null, null))));
    }

    private static ScaleSetInstance instance(String id) {
        return new ScaleSetInstance("vmss-rg", "agents", id);
    }

    private List<ScaleSetInstance> registered() {
        return registry.getEntries().stream().map(ScaleSetInstanceRegistry.Entry::getInstance).toList();
    }

    @Test
    void scaleOutRecordsTheNewInstancesAndDeletesAnyExtraOnes() throws Exception {
        PagedIterable<VirtualMachineScaleSetVM> before = instances("0");
        PagedIterable<VirtualMachineScaleSetVM> after = instances("0", "1", "2", "3");
        when(scaleSet.virtualMachines().list()).thenReturn(before, after);
        when(scaleSets.updateAsync(anyString(), anyString(), any()))
                .thenReturn(Mono.just(new VirtualMachineScaleSetInner()));

        List<ScaleSetInstance> added = new ScaleSetProvisioner(cloud, template, registry).scaleOut(2);

        assertThat(added, contains(instance("1"), instance("2")));
        verify(azure.virtualMachineScaleSets()).deleteInstances("vmss-rg", "agents", List.of("3"), false);
        assertThat(registered(), contains(instance("1"), instance("2")));
        assertThat(registry.countsByTemplate("azure").get("vmss"), is(2));
        // the scale out is no longer pending
        assertThat(registry.getAbandonedScaleOuts(), empty());
    }

    @Test
    void anExtraInstanceThatCannotBeDeletedIsCounted() throws Exception {
        PagedIterable<VirtualMachineScaleSetVM> before = instances("0");
        PagedIterable<VirtualMachineScaleSetVM> after = instances("0", "1", "2");
        when(scaleSet.virtualMachines().list()).thenReturn(before, after);
        when(scaleSets.updateAsync(anyString(), anyString(), any()))
                .thenReturn(Mono.just(new VirtualMachineScaleSetInner()));
        VirtualMachineScaleSets collection = azure.virtualMachineScaleSets();
        doThrow(new IllegalStateException("busy")).when(collection)
                .deleteInstances("vmss-rg", "agents", List.of("2"), false);

        new ScaleSetProvisioner(cloud, template, registry).scaleOut(1);

        // only the instance asked for was counted
        verify(cloud).adjustApproximateVirtualMachineCount(1, template);
        assertThat(registered(), contains(instance("1"), instance("2")));
    }

    @Test
    void aFailedScaleOutDeletesTheInstancesItAdded() {
        PagedIterable<VirtualMachineScaleSetVM> before = instances("0");
        PagedIterable<VirtualMachineScaleSetVM> after = instances("0", "1");
        when(scaleSet.virtualMachines().list()).thenReturn(before, after);
        when(scaleSets.updateAsync(anyString(), anyString(), any()))
                .thenReturn(Mono.error(new IllegalStateException("extension failed")));

        assertThrows(AzureCloudException.class,
                () -> new ScaleSetProvisioner(cloud, template, registry).scaleOut(2));

        verify(azure.virtualMachineScaleSets()).deleteInstances("vmss-rg", "agents", List.of("1"), false);
        assertThat(registered(), empty());
    }

    @Test
    void aFailedScaleOutKeepsTheInstancesItAddedForTemplatesThatKeepThem() {
        template.setKeepFailedDeployments(true);
        PagedIterable<VirtualMachineScaleSetVM> before = instances("0");
        PagedIterable<VirtualMachineScaleSetVM> after = instances("0", "1");
        when(scaleSet.virtualMachines().list()).thenReturn(before, after);
        when(scaleSets.updateAsync(anyString(), anyString(), any()))
                .thenReturn(Mono.error(new IllegalStateException("extension failed")));

        assertThrows(AzureCloudException.class,
                () -> new ScaleSetProvisioner(cloud, template, registry).scaleOut(2));

        verify(azure.virtualMachineScaleSets(), never())
                .deleteInstances(anyString(), anyString(), any(), anyBoolean());
        assertThat(registered(), contains(instance("1")));
        assertThat(registry.getEntries().get(0).isKept(), is(true));
    }

    @Test
    void keptInstancesOfAFailedScaleOutBeyondThoseAskedForAreCounted() {
        template.setKeepFailedDeployments(true);
        PagedIterable<VirtualMachineScaleSetVM> before = instances("0");
        PagedIterable<VirtualMachineScaleSetVM> after = instances("0", "1", "2");
        when(scaleSet.virtualMachines().list()).thenReturn(before, after);
        when(scaleSets.updateAsync(anyString(), anyString(), any()))
                .thenReturn(Mono.error(new IllegalStateException("extension failed")));

        assertThrows(AzureCloudException.class,
                () -> new ScaleSetProvisioner(cloud, template, registry).scaleOut(1));

        // the agent asked for was counted, and the other instance is counted too
        verify(cloud).adjustApproximateVirtualMachineCount(1, template);
    }

    @Test
    void aScaleOutWithoutCapacityHoldsTheTemplateBackForAWhile() throws Exception {
        PagedIterable<VirtualMachineScaleSetVM> before = instances("0");
        PagedIterable<VirtualMachineScaleSetVM> after = instances("0");
        when(scaleSet.virtualMachines().list()).thenReturn(before, after);
        ManagementError error = new ManagementError("AllocationFailed", "Allocation failed. We do not have "
                + "sufficient capacity for the requested VM size in this region.");
        when(scaleSets.updateAsync(anyString(), anyString(), any()))
                .thenReturn(Mono.error(new ManagementException(error.getMessage(), null, error)));
        List<NodeProvisioner.PlannedNode> planned = new ArrayList<>();

        new ScaleSetProvisioner(cloud, template, registry).provision(1, planned, false);

        assertThrows(ExecutionException.class, () -> planned.get(0).future.get());
        assertThat(template.retrieveTemplateProvisionStrategy().isNoCapacity(), is(true));
        assertThat(template.retrieveTemplateProvisionStrategy().isVerifiedFailed(), is(false));
        assertThat(template.getTemplateStatusDetails(),
                startsWith("No capacity for scale set agents (AllocationFailed), trying other templates until "));
    }

    @Test
    void theInstancesOfAFailedScaleOutThatStillExistStayCounted() {
        PagedIterable<VirtualMachineScaleSetVM> before = instances("0");
        PagedIterable<VirtualMachineScaleSetVM> after = instances("0", "1", "2");
        when(scaleSet.virtualMachines().list()).thenReturn(before, after);
        when(scaleSets.updateAsync(anyString(), anyString(), any()))
                .thenReturn(Mono.error(new IllegalStateException("extension failed")));
        VirtualMachineScaleSets collection = azure.virtualMachineScaleSets();
        doThrow(new IllegalStateException("busy")).when(collection)
                .deleteInstances("vmss-rg", "agents", List.of("2"), false);
        AtomicInteger remaining = new AtomicInteger();

        assertThrows(AzureCloudException.class,
                () -> new ScaleSetProvisioner(cloud, template, registry).scaleOut(3, remaining));

        // 1 was deleted, 2 could not be, and is left for the clean up
        assertThat(remaining.get(), is(1));
        assertThat(registered(), contains(instance("2")));
        // and Azure may still add instances, which the clean up looks for once it has finished
        assertThat(registry.getAbandonedScaleOuts().size(), is(1));
    }

    @Test
    void aScaleOutWhoseInstancesCouldNotBeListedIsLeftForTheCleanUp() {
        PagedIterable<VirtualMachineScaleSetVM> before = instances("0");
        when(scaleSet.virtualMachines().list()).thenReturn(before).thenThrow(new IllegalStateException("throttled"));
        when(scaleSets.updateAsync(anyString(), anyString(), any()))
                .thenReturn(Mono.just(new VirtualMachineScaleSetInner()));

        assertThrows(AzureCloudException.class,
                () -> new ScaleSetProvisioner(cloud, template, registry).scaleOut(1));

        assertThat(registry.getAbandonedScaleOuts().size(), is(1));
        assertThat(registry.getAbandonedScaleOuts().get(0).getBefore(), is(Set.of("0")));
    }

    @Test
    void theAgentOfAnInstanceIsNamedAfterItAndReachedOnItsPrivateIp() throws Exception {
        AzureVMAgent agent = ScaleSetAgents.createAgent(new ProvisioningActivity.Id("azure", "vmss"), template, cloud,
                instance("4"), new ScaleSetService.InstanceDetails("10.0.0.7", OperatingSystemTypes.LINUX));

        assertThat(agent.getNodeName(), is("agents_4"));
        assertThat(agent.getScaleSetInstance(), is(instance("4")));
        assertThat(agent.getResourceGroupName(), is("vmss-rg"));
        assertThat(agent.getPublicDNSName(), is("10.0.0.7"));
        assertThat(agent.getPrivateIP(), is("10.0.0.7"));
        assertThat(agent.getOsType(), is(OperatingSystemTypes.LINUX));
        assertThat(agent.getAgentLaunchMethod(), is("JNLP"));
        assertThat(agent.getLauncher(), instanceOf(JNLPLauncher.class));
        // stopping an idle agent is not supported, it is deleted instead
        assertThat(agent.isShutdownOnIdle(), is(false));
        // the scale set says whether the init script runs as root, not the template's hidden OS settings
        assertThat(agent.getExecuteInitScriptAsRoot(), is(true));
        template.getScaleSet().setExecuteInitScriptAsRoot(false);
        assertThat(ScaleSetAgents.createAgent(new ProvisioningActivity.Id("azure", "vmss"), template, cloud,
                instance("5"), new ScaleSetService.InstanceDetails("10.0.0.8", OperatingSystemTypes.LINUX))
                .getExecuteInitScriptAsRoot(), is(false));
        assertThat(agent.getTemplateName(), is("vmss"));
    }

    @Test
    void sshAgentsOfAScaleSetAreLaunchedOverSsh() throws Exception {
        template.setLauncher(new AzureSSHLauncher());

        AzureVMAgent agent = ScaleSetAgents.createAgent(new ProvisioningActivity.Id("azure", "vmss"), template, cloud,
                instance("4"), new ScaleSetService.InstanceDetails("10.0.0.7", OperatingSystemTypes.WINDOWS));

        assertThat(agent.getAgentLaunchMethod(), is("SSH"));
        assertThat(agent.getLauncher(), instanceOf(AzureVMAgentSSHLauncher.class));
        assertThat(agent.getOsType(), is(OperatingSystemTypes.WINDOWS));
        // run once connected
        assertThat(agent.getInitScript(), is("echo started"));
    }

    private void runCommandOutputs(String stdout) {
        RunCommandResult result = mock(RunCommandResult.class);
        when(result.value()).thenReturn(List.of(new InstanceViewStatus().withCode("ProvisioningState/succeeded")
                .withMessage("Enable succeeded: \n[stdout]\n" + stdout + "\n[stderr]\n")));
        when(azure.virtualMachineScaleSets().runCommandVMInstanceAsync(anyString(), anyString(), anyString(), any()))
                .thenReturn(Mono.just(result));
    }

    @Test
    void anEmptyInitScriptIsRefusedBeforeTheScaleSetIsScaledOut() {
        // such as one a URL returned
        template.setInitScript(new InlineInitScript(" "));
        List<PlannedNode> planned = new ArrayList<>();

        new ScaleSetProvisioner(cloud, template, registry).provision(1, planned, false);

        ExecutionException e = assertThrows(ExecutionException.class, () -> planned.get(0).future.get());
        assertThat(org.apache.commons.lang3.exception.ExceptionUtils.getStackTrace(e),
                containsString("init script of template vmss is empty"));
        verify(scaleSets, never()).updateAsync(anyString(), anyString(), any());
    }

    @Test
    void inboundAgentsAreNotWaitedForWhenTheirInitScriptFails() throws Exception {
        AzureVMAgent agent = ScaleSetAgents.createAgent(new ProvisioningActivity.Id("azure", "vmss"), template, cloud,
                instance("4"), new ScaleSetService.InstanceDetails("10.0.0.7", OperatingSystemTypes.LINUX));
        runCommandOutputs("jenkins-init-script-exit=1");

        AzureCloudException e = assertThrows(AzureCloudException.class, () -> new ScaleSetProvisioner(cloud, template,
                registry).connect(agent, instance("4"), OperatingSystemTypes.LINUX));

        assertThat(e.getMessage(), containsString("failed with exit code 1"));
        verify(cloud, never()).waitUntilJNLPNodeIsOnline(any());
    }

    @Test
    void inboundAgentsAreStartedWithRunCommandWithTheirSecret() throws Exception {
        AzureVMAgent agent = ScaleSetAgents.createAgent(new ProvisioningActivity.Id("azure", "vmss"), template, cloud,
                instance("4"), new ScaleSetService.InstanceDetails("10.0.0.7", OperatingSystemTypes.LINUX));
        doNothing().when(cloud).waitUntilJNLPNodeIsOnline(any());
        runCommandOutputs("started\njenkins-init-script-exit=0");

        new ScaleSetProvisioner(cloud, template, registry).connect(agent, instance("4"), OperatingSystemTypes.LINUX);

        ArgumentCaptor<RunCommandInput> input = ArgumentCaptor.forClass(RunCommandInput.class);
        verify(azure.virtualMachineScaleSets()).runCommandVMInstanceAsync(eq("vmss-rg"), eq("agents"), eq("4"),
                input.capture());
        assertThat(input.getValue().commandId(), is("RunShellScript"));
        String script = String.join("\n", input.getValue().script());
        String secret = JnlpAgentReceiver.SLAVE_SECRET.mac("agents_4");
        // in the script Run Command writes, rather than on a command line
        assertThat(script, containsString(Base64.getEncoder().encodeToString(("set -- '" + j.getURL()
                + "' 'agents_4' '" + secret + "'\necho started").getBytes(StandardCharsets.UTF_8))));
        verify(cloud).waitUntilJNLPNodeIsOnline(agent);
        // the scale set model, the same for all instances, is not changed to start the agent
        verify(scaleSets, never()).updateAsync(anyString(), anyString(), any());
    }

    @Test
    void inboundAgentsTakeNoBuildsUntilTheirInitScriptHasFinished() throws Exception {
        AzureVMAgent agent = ScaleSetAgents.createAgent(new ProvisioningActivity.Id("azure", "vmss"), template, cloud,
                instance("4"), new ScaleSetService.InstanceDetails("10.0.0.7", OperatingSystemTypes.LINUX));
        j.jenkins.addNode(agent);
        List<Boolean> accepting = new ArrayList<>();
        doAnswer(invocation -> {
            accepting.add(agent.getComputer().isAcceptingTasks());
            return null;
        }).when(cloud).waitUntilJNLPNodeIsOnline(any());
        runCommandOutputs("started\njenkins-init-script-exit=0");

        new ScaleSetProvisioner(cloud, template, registry).connect(agent, instance("4"), OperatingSystemTypes.LINUX);

        // the agent the script starts could otherwise take a build before the script has finished
        assertThat(accepting, contains(false));
        assertThat(agent.getComputer().isAcceptingTasks(), is(true));
    }

    @Test
    void anInboundAgentWhoseInitScriptFailedTakesNoBuilds() throws Exception {
        AzureVMAgent agent = ScaleSetAgents.createAgent(new ProvisioningActivity.Id("azure", "vmss"), template, cloud,
                instance("4"), new ScaleSetService.InstanceDetails("10.0.0.7", OperatingSystemTypes.LINUX));
        j.jenkins.addNode(agent);
        runCommandOutputs("started\njenkins-init-script-exit=1");

        assertThrows(AzureCloudException.class, () -> new ScaleSetProvisioner(cloud, template, registry)
                .connect(agent, instance("4"), OperatingSystemTypes.LINUX));

        assertThat(agent.getComputer().isAcceptingTasks(), is(false));
    }
}
