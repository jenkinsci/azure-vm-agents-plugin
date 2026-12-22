package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.azure.resourcemanager.resources.models.GenericResource;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.resources.ExistingResourceGroup;
import com.microsoft.azure.vmagent.util.Constants;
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
}
