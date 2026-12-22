package com.microsoft.azure.vmagent.test.jcasc;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.AzureVMCloud;
import com.microsoft.azure.vmagent.AzureVMCloudRetensionStrategy;
import com.microsoft.azure.vmagent.availability.NoAvailabilityRequired;
import com.microsoft.azure.vmagent.image.MarketplaceImage;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.os.LinuxOSConfiguration;
import com.microsoft.azure.vmagent.resources.NewStorageAccount;
import com.microsoft.azure.vmagent.util.Constants;
import hudson.model.Node;
import io.jenkins.plugins.casc.ConfigurationContext;
import io.jenkins.plugins.casc.ConfiguratorRegistry;
import io.jenkins.plugins.casc.misc.ConfiguredWithCode;
import io.jenkins.plugins.casc.misc.JenkinsConfiguredWithCodeRule;
import io.jenkins.plugins.casc.misc.junit.jupiter.WithJenkinsConfiguredWithCode;
import io.jenkins.plugins.casc.model.CNode;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Paths;

import static io.jenkins.plugins.casc.misc.Util.getJenkinsRoot;
import static io.jenkins.plugins.casc.misc.Util.toYamlString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.core.Is.is;

/**
 * Configuration with only the required settings: everything else has a default, which is not exported.
 */
@WithJenkinsConfiguredWithCode
class MinimalConfigAsCodeTest {

    @Test
    @ConfiguredWithCode("minimal.yaml")
    void importAppliesDefaults(JenkinsConfiguredWithCodeRule r) {
        AzureVMCloud cloud = (AzureVMCloud) r.jenkins.clouds.get(0);
        // the default, a new resource group named jenkins
        assertThat(cloud.getResourceGroup(), nullValue());
        assertThat(cloud.getResourceGroupReferenceType(), is(Constants.RESOURCE_GROUP_REFERENCE_TYPE_NEW));
        assertThat(cloud.getResourceGroupName(), is(Constants.DEFAULT_RESOURCE_GROUP_NAME));
        assertThat(cloud.getMaxVirtualMachinesLimit(), is(Constants.DEFAULT_MAX_VM_LIMIT));
        assertThat(cloud.getDeploymentTimeout(), is(Constants.DEFAULT_DEPLOYMENT_TIMEOUT_SEC));

        AzureVMAgentTemplate template = cloud.getVmTemplates().get(0);
        assertThat(template.getBuiltInImage(), is("Ubuntu 24.04 LTS"));
        assertThat(template.getOperatingSystem(), instanceOf(LinuxOSConfiguration.class));
        assertThat(template.getLauncher(), instanceOf(AzureSSHLauncher.class));
        assertThat(template.getAvailabilityType(), instanceOf(NoAvailabilityRequired.class));
        assertThat(template.getStorageAccount(), instanceOf(NewStorageAccount.class));
        assertThat(template.getStorageAccountType(), is("Standard_LRS"));
        assertThat(template.getDiskType(), is(Constants.DISK_MANAGED));
        assertThat(template.getNoOfParallelJobs(), is(1));
        assertThat(template.getUsageMode(), is(Node.Mode.NORMAL));
        assertThat(template.getJavaPath(), is("java"));
        assertThat(template.getMaximumDeploymentSize(), is(10));
        assertThat(template.getDoNotUseMachineIfInitFails(), is(true));
        assertThat(((AzureVMCloudRetensionStrategy) template.getRetentionStrategy()).getIdleTerminationMinutes(),
                is(60L));

        AzureVMAgentTemplate marketplace = cloud.getVmTemplates().get(1);
        assertThat(marketplace.getImage(), instanceOf(MarketplaceImage.class));
        assertThat(marketplace.getImageReference().getVersion(), is("latest"));
        assertThat(marketplace.getBuiltInImage(), nullValue());
        assertThat(marketplace.getLauncher(), instanceOf(AzureSSHLauncher.class));
    }

    @Test
    @ConfiguredWithCode("minimal.yaml")
    void exportLeavesOutDefaults(JenkinsConfiguredWithCodeRule r) throws Exception {
        ConfigurationContext context = new ConfigurationContext(ConfiguratorRegistry.get());
        CNode clouds = getJenkinsRoot(context).get("clouds");

        String expected = Files.readString(Paths.get(getClass().getResource("expectedMinimal.yaml").toURI()));
        assertThat(toYamlString(clouds), is(expected));
    }
}
