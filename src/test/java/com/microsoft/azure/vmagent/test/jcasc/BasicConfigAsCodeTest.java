package com.microsoft.azure.vmagent.test.jcasc;

import com.microsoft.azure.vmagent.AzureTagPair;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.AzureVMCloud;
import com.microsoft.azure.vmagent.AzureVMCloudRetensionStrategy;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.os.LinuxOSConfiguration;
import com.microsoft.azure.vmagent.resources.NewResourceGroup;
import com.microsoft.azure.vmagent.resources.NewStorageAccount;
import hudson.model.Node;
import hudson.slaves.EnvironmentVariablesNodeProperty;
import io.jenkins.plugins.casc.ConfigurationContext;
import io.jenkins.plugins.casc.ConfiguratorRegistry;
import io.jenkins.plugins.casc.misc.ConfiguredWithCode;
import io.jenkins.plugins.casc.misc.JenkinsConfiguredWithCodeRule;
import io.jenkins.plugins.casc.misc.junit.jupiter.WithJenkinsConfiguredWithCode;
import io.jenkins.plugins.casc.model.CNode;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Paths;
import com.microsoft.azure.vmagent.security.TrustedLaunch;

import static io.jenkins.plugins.casc.misc.Util.getJenkinsRoot;
import static io.jenkins.plugins.casc.misc.Util.toYamlString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.core.Is.is;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@WithJenkinsConfiguredWithCode
class BasicConfigAsCodeTest {

    @Test
    @ConfiguredWithCode("basic.yaml")
    void importBasicConfiguration(JenkinsConfiguredWithCodeRule r) {
        AzureVMCloud cloud = (AzureVMCloud) r.jenkins.clouds.get(0);

        // cloud
        assertThat(cloud.getCloudName(), is("azure"));
        assertThat(cloud.getAzureCredentialsId(), is("azure-cred"));
        assertThat(cloud.getDeploymentTimeout(), is(1200));
        assertThat(cloud.getMaxVirtualMachinesLimit(), is(10));

        assertThat(cloud.getResourceGroup(), is(new NewResourceGroup("vm-agent")));

        // vmTemplate
        AzureVMAgentTemplate template = cloud.getVmTemplates().get(0);

        assertThat(template.getLauncher(), instanceOf(AzureSSHLauncher.class));
        assertThat(template.getCredentialsId(), is("admin-cred"));
        assertThat(template.getDoNotUseMachineIfInitFails(), is(true));
        assertThat(template.getOperatingSystem(), instanceOf(LinuxOSConfiguration.class));
        assertThat(template.getOsType(), is("Linux"));
        assertThat(template.isDisableWindowsUpdates(), is(false));
        assertThat(template.getLicenseType(), is("RHEL_BYOS"));
        assertThat(template.isEnableMSI(), is(false));
        assertThat(template.getUserAssignedIdentity(), nullValue());
        assertThat(template.hasEphemeralOSDisk(), is(false));
        // configurations from before confidential VMs keep using trusted launch
        assertThat(template.getSecurityType(), is(new TrustedLaunch()));
        assertThat(template.getExecuteInitScriptAsRoot(), is(true));
        assertThat(template.getTags(), contains(new AzureTagPair("env", "test")));

        assertThat(template.getImage(), instanceOf(BuiltInImage.class));
        BuiltInImage image = (BuiltInImage) template.getImage();
        assertThat(image.getName(), is("Ubuntu 16.14 LTS"));
        assertThat(image.isInstallDocker(), is(true));
        assertThat(image.isInstallGit(), is(true));
        assertThat(image.isInstallMaven(), is(true));
        assertThat(image.isInstallQemu(), is(true));

        assertThat(template.getLabels(), is("ubuntu"));
        assertThat(template.getLocation(), is("East US"));
        assertThat(template.getStorageAccount(), is(new NewStorageAccount("agent-storage")));

        assertThat(template.getNoOfParallelJobs(), is(1));
        assertThat(template.getOsDiskSize(), is(0));
        assertThat(template.getOsType(), is("Linux"));

        AzureVMCloudRetensionStrategy retentionStrategy = (AzureVMCloudRetensionStrategy) template.getRetentionStrategy();
        assertThat(retentionStrategy.getIdleTerminationMinutes(), is(60L));

        assertThat(template.isShutdownOnIdle(), is(false));

        assertThat(template.getStorageAccountType(), is("Standard_LRS"));

        assertThat(template.isTemplateDisabled(), is(false));
        assertThat(template.getTemplateName(), is("ubuntu"));

        assertThat(template.getUsageMode(), is(Node.Mode.NORMAL));
        assertThat(template.getUsePrivateIP(), is(false));

        assertThat(template.getVirtualMachineSize(), is("Standard_DS2_v2"));

        assertNotNull(template.getNodeProperties());
        EnvironmentVariablesNodeProperty property = template.getNodeProperties().get(EnvironmentVariablesNodeProperty.class);
        assertNotNull(property, "The EnvironmentVariablesNodeProperty should not be null");
        assertTrue(property.getEnvVars().containsKey("FOO"), "The environment variable FOO should exist");

    }

    @Test
    @ConfiguredWithCode("basic.yaml")
    void exportBasicConfiguration(JenkinsConfiguredWithCodeRule r) throws Exception {
        ConfiguratorRegistry registry = ConfiguratorRegistry.get();
        ConfigurationContext context = new ConfigurationContext(registry);
        final CNode cloud = getJenkinsRoot(context).get("clouds");

        String exportedCloud = toYamlString(cloud);

        String expectedYaml = new String(Files.readAllBytes(Paths.get(getClass()
                .getResource("expectedBasic.yaml").toURI())));

        assertThat(exportedCloud, is(expectedYaml));
    }
}
