package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.azure.resourcemanager.resources.models.GenericResource;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.resources.ExistingResourceGroup;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.azure.vmagent.util.FailureStage;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * The leaked resource clean up leaves the VMs of failed deployments alone for templates that keep them.
 */
@WithJenkins
class KeepFailedDeploymentsTest {

    private static AzureVMAgentTemplate template(String name, boolean keep) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(name, "UK South", "Standard_D2s_v5", "admin",
                new BuiltInImage(Constants.UBUNTU_2404_LTS));
        template.setKeepFailedDeployments(keep);
        return template;
    }

    private static GenericResource resource(String type, String name, String cloud, String template) {
        GenericResource resource = mock(GenericResource.class);
        when(resource.type()).thenReturn(type);
        when(resource.name()).thenReturn(name);
        when(resource.tags()).thenReturn(template == null ? Map.of() : Map.of(
                Constants.AZURE_CLOUD_TAG_NAME, cloud, Constants.AZURE_TEMPLATE_TAG_NAME, template));
        return resource;
    }

    @Test
    void onlyTheVirtualMachinesOfTemplatesThatKeepThemAreKept(JenkinsRule j) {
        AzureVMCloud cloud = new AzureVMCloud("azure", "credentials", new ExistingResourceGroup("agents"));
        cloud.setVmTemplates(List.of(template("debug", true), template("normal", false)));

        List<String> kept = AzureVMAgentCleanUpTask.keptVirtualMachines(List.of(cloud), List.of(
                resource("Microsoft.Compute/virtualMachines", "debug1a2b3c", "azure", "debug"),
                resource("Microsoft.Compute/virtualMachines", "normal1a2b3c", "azure", "normal"),
                resource("Microsoft.Compute/virtualMachines", "debug4d5e6f", "other-cloud", "debug"),
                resource("Microsoft.Network/networkInterfaces", "debug1a2b3cNIC", "azure", null)));

        assertThat(kept, contains("debug1a2b3c"));
    }

    @Test
    void anotherCloudInTheSameResourceGroupKeepsThemToo(JenkinsRule j) {
        AzureVMCloud cloud = new AzureVMCloud("azure", "credentials", new ExistingResourceGroup("agents"));
        cloud.setVmTemplates(List.of(template("normal", false)));
        AzureVMCloud other = new AzureVMCloud("other-cloud", "credentials", new ExistingResourceGroup("agents"));
        other.setVmTemplates(List.of(template("debug", true)));

        List<String> kept = AzureVMAgentCleanUpTask.keptVirtualMachines(List.of(cloud, other), List.of(
                resource("Microsoft.Compute/virtualMachines", "debug4d5e6f", "other-cloud", "debug"),
                resource("Microsoft.Compute/virtualMachines", "normal1a2b3c", "azure", "normal")));

        assertThat(kept, contains("debug4d5e6f"));
    }

    @Test
    void nothingIsKeptByDefault(JenkinsRule j) {
        AzureVMCloud cloud = new AzureVMCloud("azure", "credentials", new ExistingResourceGroup("agents"));
        cloud.setVmTemplates(List.of(template("normal", false)));

        assertThat(AzureVMAgentCleanUpTask.keptVirtualMachines(List.of(cloud), List.of(
                resource("Microsoft.Compute/virtualMachines", "normal1a2b3c", "azure", "normal"))), empty());
    }

    private AzureVMCloud cloudWithOneVm(AzureVMAgentTemplate template, AzureVMManagementServiceDelegate delegate) {
        AzureVMCloud cloud = spy(new AzureVMCloud("azure", "credentials", new ExistingResourceGroup("agents")));
        doReturn(delegate).when(cloud).getServiceDelegate();
        template.addAzureCloudReference(cloud);
        cloud.adjustApproximateVirtualMachineCount(1, template);
        return cloud;
    }

    @Test
    void aFailedVmIsKeptAndStillCountedWhenTheTemplateKeepsThem(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template("kept", true);
        AzureVMManagementServiceDelegate delegate = mock(AzureVMManagementServiceDelegate.class);
        when(delegate.virtualMachineExists("kept0", "agents")).thenReturn(true);
        AzureVMCloud cloud = cloudWithOneVm(template, delegate);

        cloud.handleProvisioningFailure(template, "kept0", new Exception("timed out"), FailureStage.PROVISIONING);

        verify(delegate, never()).terminateVirtualMachine(anyString(), any(AzureVMAgentTemplate.class));
        assertThat(cloud.getApproximateVirtualMachineCountForTemplate(template), is(1));
        assertThat(template.isProvisioningFailing(), is(true));
    }

    @Test
    void aFailedVmIsDeletedAndNoLongerCountedByDefault(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template("deleted", false);
        AzureVMManagementServiceDelegate delegate = mock(AzureVMManagementServiceDelegate.class);
        AzureVMCloud cloud = cloudWithOneVm(template, delegate);

        cloud.handleProvisioningFailure(template, "deleted0", new Exception("timed out"),
                FailureStage.PROVISIONING);

        verify(delegate).terminateVirtualMachine("deleted0", template);
        assertThat(cloud.getApproximateVirtualMachineCountForTemplate(template), is(0));
        assertThat(template.isProvisioningFailing(), is(true));
    }

    @Test
    void aFailedDeploymentWithoutAVmIsNoLongerCountedEvenWhenKept(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template("kept", true);
        AzureVMManagementServiceDelegate delegate = mock(AzureVMManagementServiceDelegate.class);
        AzureVMCloud cloud = cloudWithOneVm(template, delegate);

        cloud.handleProvisioningFailure(template, null, new Exception("quota"), FailureStage.DEPLOYMENT);

        verify(delegate, never()).terminateVirtualMachine(anyString(), any(AzureVMAgentTemplate.class));
        assertThat(cloud.getApproximateVirtualMachineCountForTemplate(template), is(0));
    }

    @Test
    void aKeptDeploymentThatFailedBeforeCreatingItsVmIsNoLongerCounted(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template("kept", true);
        AzureVMManagementServiceDelegate delegate = mock(AzureVMManagementServiceDelegate.class);
        when(delegate.virtualMachineExists("kept0", "agents")).thenReturn(false);
        AzureVMCloud cloud = cloudWithOneVm(template, delegate);

        // such as a data disk that failed to deploy
        cloud.handleProvisioningFailure(template, "kept0", new Exception("disk failed"), FailureStage.PROVISIONING);

        verify(delegate, never()).terminateVirtualMachine(anyString(), any(AzureVMAgentTemplate.class));
        assertThat(cloud.getApproximateVirtualMachineCountForTemplate(template), is(0));
    }

    @Test
    void aKeptVmThatCannotBeCheckedStaysCounted(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template("kept", true);
        AzureVMManagementServiceDelegate delegate = mock(AzureVMManagementServiceDelegate.class);
        when(delegate.virtualMachineExists(anyString(), any())).thenThrow(AzureCloudException.create("throttled"));
        AzureVMCloud cloud = cloudWithOneVm(template, delegate);

        cloud.handleProvisioningFailure(template, "kept0", new Exception("timed out"), FailureStage.PROVISIONING);

        assertThat(cloud.getApproximateVirtualMachineCountForTemplate(template), is(1));
    }

    @Test
    void aFailureTheSshLauncherReportedIsNotRecordedTwice(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template("deleted", false);
        AzureVMManagementServiceDelegate delegate = mock(AzureVMManagementServiceDelegate.class);
        AzureVMCloud cloud = cloudWithOneVm(template, delegate);

        cloud.handleProvisioningFailure(template, "deleted0", new Exception("could not connect"),
                FailureStage.POSTPROVISIONING, false);

        verify(delegate).terminateVirtualMachine("deleted0", template);
        assertThat(template.isProvisioningFailing(), is(false));
    }
}
