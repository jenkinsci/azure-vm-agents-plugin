package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.azure.core.http.rest.PagedFlux;
import com.azure.core.http.rest.PagedIterable;
import com.azure.core.http.rest.PagedResponseBase;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSet;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSetVM;
import com.azure.resourcemanager.resources.models.GenericResource;
import com.microsoft.azure.vmagent.launcher.AzureInboundLauncher;
import com.microsoft.azure.vmagent.resources.ExistingResourceGroup;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstance;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstanceRegistry;
import com.microsoft.azure.vmagent.scaleset.ScaleSetService;
import com.microsoft.azure.vmagent.scaleset.UniformScaleSet;
import com.microsoft.azure.vmagent.util.AzureUtil;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import com.microsoft.azure.vmagent.util.Constants;
import hudson.slaves.DumbSlave;
import hudson.slaves.JNLPLauncher;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jenkinsci.plugins.cloudstats.ProvisioningActivity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import reactor.core.publisher.Mono;

/**
 * Deleting agents on scale set instances, and the clean up of the instances the plugin added.
 */
@WithJenkins
class ScaleSetCleanUpTest {

    private JenkinsRule j;
    private AzureResourceManager azure;
    private VirtualMachineScaleSet scaleSet;
    private AzureVMCloud cloud;
    private AzureVMAgentTemplate template;

    @BeforeEach
    void setUp(JenkinsRule j) {
        this.j = j;
        azure = mock(AzureResourceManager.class, RETURNS_DEEP_STUBS);
        scaleSet = mock(VirtualMachineScaleSet.class, RETURNS_DEEP_STUBS);
        when(azure.virtualMachineScaleSets().getByResourceGroup("vmss-rg", "agents")).thenReturn(scaleSet);
        cloud = spy(new AzureVMCloud("azure", "azure-cred", new ExistingResourceGroup("agents-rg")));
        doReturn(AzureVMManagementServiceDelegate.getInstance(azure, "azure-cred")).when(cloud).getServiceDelegate();
        doReturn(azure).when(cloud).getAzureClient();
        template = new AzureVMAgentTemplate("vmss", null, null, "admin", null);
        UniformScaleSet reference = new UniformScaleSet("agents");
        reference.setResourceGroup("vmss-rg");
        template.setScaleSet(reference);
        template.setLauncher(new AzureInboundLauncher());
        cloud.setVmTemplates(List.of(template));
        j.jenkins.clouds.add(cloud);
    }

    private static ScaleSetInstance instance(String id) {
        return new ScaleSetInstance("vmss-rg", "agents", id);
    }

    private static <T> PagedIterable<T> paged(List<T> items) {
        return new PagedIterable<>(new PagedFlux<>(() -> Mono.just(
                new PagedResponseBase<Void, T>(null, 200, null, items, null, null))));
    }

    private void instancesInAzure(String... ids) {
        List<VirtualMachineScaleSetVM> vms = Arrays.stream(ids).map(id -> {
            VirtualMachineScaleSetVM vm = mock(VirtualMachineScaleSetVM.class);
            when(vm.instanceId()).thenReturn(id);
            return vm;
        }).toList();
        PagedIterable<VirtualMachineScaleSetVM> list = paged(vms);
        when(scaleSet.virtualMachines().list()).thenReturn(list);
    }

    private static List<ScaleSetInstance> registered(ScaleSetInstanceRegistry registry) {
        return registry.getEntries().stream().map(ScaleSetInstanceRegistry.Entry::getInstance).toList();
    }

    private AzureVMAgent agent(String id) throws Exception {
        return ScaleSetAgents.createAgent(new ProvisioningActivity.Id("azure", "vmss"), template, cloud,
                instance(id), new ScaleSetService.InstanceDetails("10.0.0." + id, OperatingSystemTypes.LINUX));
    }

    @Test
    void onlyInstancesThePluginAddedThatHaveNoAgentAreDeleted() {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        // registered as of the time the instances were added
        registry.register("azure", "vmss", List.of(instance("1"), instance("2"), instance("4"), instance("5")));
        ScaleSetInstanceRegistry recent = new ScaleSetInstanceRegistry(null);
        recent.register("azure", "vmss", List.of(instance("3")));
        registry.keep(instance("4"));
        // instance 6 is in the scale set but the plugin didn't add it
        instancesInAzure("1", "2", "3", "4", "6");

        ScaleSetAgents.cleanUp(List.of(cloud), Set.of(instance("1")), registry, System.currentTimeMillis()
                + ScaleSetAgents.ORPHAN_GRACE_MILLIS + 1);
        ScaleSetAgents.cleanUp(List.of(cloud), Set.of(), recent, System.currentTimeMillis());

        // 1 has an agent, 3 was just added, 4 is kept, 5 no longer exists, 6 is not the plugin's
        verify(azure.virtualMachineScaleSets()).deleteInstances("vmss-rg", "agents", List.of("2"), false);
        verify(azure.virtualMachineScaleSets(), never()).deleteInstances(eq("vmss-rg"), eq("agents"),
                eq(List.of("1")), anyBoolean());
        verify(azure.virtualMachineScaleSets(), never()).deleteInstances(eq("vmss-rg"), eq("agents"),
                eq(List.of("3")), anyBoolean());
        verify(azure.virtualMachineScaleSets(), never()).deleteInstances(eq("vmss-rg"), eq("agents"),
                eq(List.of("4")), anyBoolean());
        verify(azure.virtualMachineScaleSets(), never()).deleteInstances(eq("vmss-rg"), eq("agents"),
                eq(List.of("6")), anyBoolean());
        verify(azure.virtualMachineScaleSets(), never()).deleteByResourceGroup(anyString(), anyString());
        assertThat(registered(registry), containsInAnyOrder(instance("1"), instance("4")));
        assertThat(registered(recent), containsInAnyOrder(instance("3")));
    }

    @Test
    void theInstancesOfADeletedScaleSetAreForgotten() {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        registry.register("azure", "vmss", List.of(instance("1")));
        when(azure.virtualMachineScaleSets().getByResourceGroup("vmss-rg", "agents")).thenReturn(null);

        ScaleSetAgents.cleanUp(List.of(cloud), Set.of(), registry,
                System.currentTimeMillis() + ScaleSetAgents.ORPHAN_GRACE_MILLIS + 1);

        assertThat(registry.getEntries(), empty());
        verify(azure.virtualMachineScaleSets(), never())
                .deleteInstances(anyString(), anyString(), any(), anyBoolean());
    }

    @Test
    void instancesOfOtherCloudsAreLeftToThem() {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        registry.register("other-cloud", "vmss", List.of(instance("1")));
        instancesInAzure("1");

        ScaleSetAgents.cleanUp(List.of(cloud), Set.of(), registry,
                System.currentTimeMillis() + ScaleSetAgents.ORPHAN_GRACE_MILLIS + 1);

        assertThat(registered(registry), containsInAnyOrder(instance("1")));
        verify(azure.virtualMachineScaleSets(), never())
                .deleteInstances(anyString(), anyString(), any(), anyBoolean());
    }

    @Test
    void theLeakedResourceCleanUpLeavesScaleSetsAlone() {
        AzureUtil.DeploymentTag tag = new AzureUtil.DeploymentTag("jenkins/100000");
        AzureVMAgentCleanUpTask.DeploymentRegistrar registrar = mock(AzureVMAgentCleanUpTask.DeploymentRegistrar.class);
        when(registrar.getDeploymentTag()).thenReturn(tag);
        GenericResource scaleSetResource = resource("Microsoft.Compute/virtualMachineScaleSets", "agents");
        GenericResource nic = resource("Microsoft.Network/networkInterfaces", "leakedNIC");
        PagedIterable<GenericResource> resources = paged(List.of(scaleSetResource, nic));
        when(azure.genericResources().listByResourceGroup("agents-rg")).thenReturn(resources);

        new AzureVMAgentCleanUpTask().cleanLeakedResources(cloud, "agents-rg", registrar);

        verify(azure.genericResources()).deleteById("/id/leakedNIC");
        verify(azure.genericResources(), never()).deleteById("/id/agents");
        verify(azure.virtualMachineScaleSets(), never()).deleteById(anyString());
        verify(azure.virtualMachineScaleSets(), never()).deleteByResourceGroup(anyString(), anyString());
    }

    private static GenericResource resource(String type, String name) {
        GenericResource resource = mock(GenericResource.class);
        when(resource.type()).thenReturn(type);
        when(resource.name()).thenReturn(name);
        when(resource.id()).thenReturn("/id/" + name);
        // tagged as the plugin tags what it deploys, which a scale set made from one of its templates might copy
        when(resource.tags()).thenReturn(Map.of(Constants.AZURE_RESOURCES_TAG_NAME, "jenkins/1"));
        return resource;
    }

    @Test
    void deletingAnAgentDeletesOnlyItsInstance() throws Exception {
        ScaleSetInstanceRegistry.get().register("azure", "vmss", List.of(instance("7")));
        cloud.adjustApproximateVirtualMachineCount(1, template);
        AzureVMAgent agent = agent("7");
        j.jenkins.addNode(agent);

        agent.deprovision(Messages._Idle_Timeout_Delete());

        verify(azure.virtualMachineScaleSets()).deleteInstances("vmss-rg", "agents", List.of("7"), false);
        verify(azure.virtualMachines(), never()).deleteByResourceGroup(anyString(), anyString());
        verify(azure.virtualMachineScaleSets(), never()).deleteByResourceGroup(anyString(), anyString());
        assertThat(j.jenkins.getNode("agents_7"), nullValue());
        assertThat(cloud.getApproximateVirtualMachineCountForTemplate(template), is(0));
        assertThat(registered(ScaleSetInstanceRegistry.get()), empty());
    }

    @Test
    void stoppingAnIdleAgentDeletesItsInstanceInstead() throws Exception {
        template.setShutdownOnIdle(true);
        AzureVMAgent agent = agent("8");
        j.jenkins.addNode(agent);

        agent.setCleanUpAction(CleanUpAction.SHUTDOWN, Messages._Build_Action_Shutdown_Agent());
        assertThat(agent.getCleanUpAction(), is(CleanUpAction.DELETE));
        agent.clearCleanUpAction();
        assertThat(agent.getCleanUpAction(), is(CleanUpAction.DELETE));

        agent.shutdown(Messages._Idle_Timeout_Shutdown());

        verify(azure.virtualMachineScaleSets()).deleteInstances("vmss-rg", "agents", List.of("8"), false);
        verify(azure.virtualMachineScaleSets(), never()).deallocate(anyString(), anyString());
        assertThat(agent.isEligibleForReuse(), is(false));
        assertThat(j.jenkins.getNode("agents_8"), nullValue());
    }

    @Test
    void theInstancesThePluginAddedCountTowardsTheLimits() {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        registry.register("azure", "vmss", List.of(instance("1"), instance("2")));
        registry.register("other-cloud", "vmss", List.of(instance("3")));

        assertThat(ScaleSetAgents.withInstanceCounts("azure", Map.of("linux", 3), registry),
                is(Map.of("linux", 3, "vmss", 2)));
        assertThat(ScaleSetAgents.withInstanceCounts("azure", Map.of("vmss", 1), registry),
                is(Map.of("vmss", 3)));
    }

    @Test
    void onlyTheAgentOfAnInstanceIsItsAgent() throws Exception {
        // a node of another kind that has an instance's name, such as one added while Jenkins was stopped
        DumbSlave other = new DumbSlave("agents_1", "/home/jenkins", new JNLPLauncher());

        assertThat(ScaleSetAgents.attachedInstances(List.of(other, agent("2"))), is(Set.of(instance("2"))));
    }

    @Test
    void theInstancesOfAScaleOutJenkinsStoppedDuringAreFoundAndDeleted() {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        registry.abandon(registry.startScaleOut("azure", "vmss", "vmss-rg", "agents", null, Set.of("0"), false));
        // 0 was there before, 1 was added by the scale out, 2 by one that finished
        registry.register("azure", "vmss", List.of(instance("2")));
        instancesInAzure("0", "1", "2");

        ScaleSetAgents.cleanUp(List.of(cloud), Set.of(instance("2")), registry, System.currentTimeMillis()
                + ScaleSetAgents.ORPHAN_GRACE_MILLIS + 1);

        verify(azure.virtualMachineScaleSets()).deleteInstances("vmss-rg", "agents", List.of("1"), false);
        verify(azure.virtualMachineScaleSets(), never()).deleteInstances(eq("vmss-rg"), eq("agents"),
                eq(List.of("0")), anyBoolean());
        verify(azure.virtualMachineScaleSets(), never()).deleteInstances(eq("vmss-rg"), eq("agents"),
                eq(List.of("2")), anyBoolean());
        assertThat(registry.getAbandonedScaleOuts(), empty());
        assertThat(registered(registry), contains(instance("2")));
    }

    @Test
    void theInstancesOfTwoAbandonedScaleOutsOfAScaleSetAreEachTheirOwn() throws Exception {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        registry.abandon(registry.startScaleOut("azure", "vmss", "vmss-rg", "agents", null, Set.of("0"), false));
        Thread.sleep(5);
        // a later one, whose template keeps the instances of a failed scale out
        registry.abandon(registry.startScaleOut("azure", "vmss", "vmss-rg", "agents", null, Set.of("0", "1"), true));
        instancesInAzure("0", "1", "2");

        ScaleSetAgents.cleanUp(List.of(cloud), Set.of(), registry, System.currentTimeMillis()
                + ScaleSetAgents.ORPHAN_GRACE_MILLIS + 1);

        verify(azure.virtualMachineScaleSets()).deleteInstances("vmss-rg", "agents", List.of("1"), false);
        verify(azure.virtualMachineScaleSets(), never()).deleteInstances(eq("vmss-rg"), eq("agents"),
                eq(List.of("2")), anyBoolean());
        assertThat(registry.getAbandonedScaleOuts(), empty());
    }

    @Test
    void theInstancesOfAScaleSetThatWasCreatedAgainAreForgottenNotDeleted() {
        ScaleSetInstanceRegistry registry = new ScaleSetInstanceRegistry(null);
        registry.register("azure", "vmss", List.of(new ScaleSetInstance(null, "set-1", "vmss-rg", "agents", "0")));
        when(scaleSet.innerModel().uniqueId()).thenReturn("set-2");
        instancesInAzure("0");

        ScaleSetAgents.cleanUp(List.of(cloud), Set.of(), registry, System.currentTimeMillis()
                + ScaleSetAgents.ORPHAN_GRACE_MILLIS + 1);

        verify(azure.virtualMachineScaleSets(), never()).deleteInstances(anyString(), anyString(), any(),
                anyBoolean());
        assertThat(registry.getEntries(), empty());
    }
}
