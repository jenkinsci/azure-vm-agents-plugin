package com.microsoft.azure.vmagent.test.jcasc;

import com.microsoft.azure.vmagent.AzureTagPair;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.AzureVMCloud;
import com.microsoft.azure.vmagent.AzureVMCloudRetensionStrategy;
import com.microsoft.azure.vmagent.DataDisk;
import com.microsoft.azure.vmagent.image.GalleryImage;
import com.microsoft.azure.vmagent.initscript.UrlInitScript;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.os.WindowsOSConfiguration;
import com.microsoft.azure.vmagent.osdisk.ManagedOSDisk;
import com.microsoft.azure.vmagent.resources.ExistingResourceGroup;
import com.microsoft.azure.vmagent.resources.NewStorageAccount;
import com.microsoft.azure.vmagent.schedule.AgentSchedule;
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
import java.util.List;
import com.microsoft.azure.vmagent.security.ConfidentialVM;

import static io.jenkins.plugins.casc.misc.Util.getJenkinsRoot;
import static io.jenkins.plugins.casc.misc.Util.toYamlString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.core.Is.is;
import static org.hamcrest.core.IsNull.nullValue;

@WithJenkinsConfiguredWithCode
class AdvancedConfigAsCodeTest {

    @Test
    @ConfiguredWithCode("advanced.yaml")
    void importAdvancedConfiguration(JenkinsConfiguredWithCodeRule r) {
        AzureVMCloud cloud = (AzureVMCloud) r.jenkins.clouds.get(0);

        // cloud
        assertThat(cloud.getCloudName(), is("azure"));
        assertThat(cloud.getCloudTags().get(0), is(new AzureTagPair("author", "gavin")));
        assertThat(cloud.getAzureCredentialsId(), is("azure-cred"));
        assertThat(cloud.getDeploymentTimeout(), is(1200));
        assertThat(cloud.getMaxVirtualMachinesLimit(), is(10));

        assertThat(cloud.getResourceGroup(), is(new ExistingResourceGroup("vm-agents")));

        // vmTemplate
        AzureVMAgentTemplate template = cloud.getVmTemplates().get(0);

        assertThat(template.getLauncher(), instanceOf(AzureSSHLauncher.class));
        assertThat(template.getImage(), instanceOf(GalleryImage.class));
        assertThat(template.getCredentialsId(), is("admin-cred"));
        assertThat(template.getDoNotUseMachineIfInitFails(), is(true));
        assertThat(template.isDisableWindowsUpdates(), is(true));
        assertThat(template.isAutoLogonEnabled(), is(true));
        assertThat(template.getAutoLogon().getScript(), is("Write-Output hello"));
        assertThat(template.isEnableMSI(), is(false));
        assertThat(template.getUserAssignedIdentityId(), is("/subscriptions/sub/resourceGroups/ids/providers/"
                + "Microsoft.ManagedIdentity/userAssignedIdentities/agents"));
        assertThat(template.getExecuteInitScriptAsRoot(), is(false));
        assertThat(template.getOperatingSystem(), instanceOf(WindowsOSConfiguration.class));
        assertThat(template.getDomainName(), is("example.com"));
        assertThat(template.getDomainJoinCredentialsId(), is("domain-cred"));
        assertThat(template.isPreInstallSsh(), is(false));

        assertThat(template.getImage(), instanceOf(GalleryImage.class));
        GalleryImage image = (GalleryImage) template.getImage();
        assertThat(image.getVersion(), is("latest"));
        assertThat(image.getDefinition(), is("Windows"));
        assertThat(image.getGalleryName(), is("gallery"));
        assertThat(image.getResourceGroup(), is("gallery"));
        assertThat(image.getSubscriptionId(), is("e5587777-5750-4d2e-9e45-d6fbae67b8ea"));

        assertThat(template.getLabels(), is("linux"));
        assertThat(template.getLocation(), is("UK South"));
        assertThat(template.getStorageAccountName(), is("agent-storage"));
        assertThat(template.getStorageAccount(), instanceOf(NewStorageAccount.class));

        assertThat(template.getNoOfParallelJobs(), is(1));
        assertThat(template.getOsDiskSize(), is(40));
        assertThat(template.getOsType(), is("Windows"));

        List<DataDisk> dataDisks = template.getDataDisks();
        assertThat(dataDisks.size(), is(3));
        assertThat(dataDisks.get(2).getSourceResourceId(),
                is("/subscriptions/sub/resourceGroups/images-rg/providers/Microsoft.Compute/snapshots/cache"));
        assertThat(dataDisks.get(2).getDiskSize(), is(0));
        assertThat(dataDisks.get(2).isStandalone(), is(true));
        assertThat(dataDisks.get(1).getDiskType().getIops(), is(5000));
        assertThat(dataDisks.get(1).getDiskType().getThroughputMBps(), is(200));
        assertThat(dataDisks.get(1).hasPerformance(), is(true));
        
        DataDisk dataDisk = dataDisks.get(0);
        assertThat(dataDisk.getDiskSize(), is(10));
        assertThat(dataDisk.getDiskType().getDiskCache(), is("ReadWrite"));
        assertThat(dataDisk.getDiskType().getSku(), is("Premium_LRS"));

        AzureVMCloudRetensionStrategy retentionStrategy = (AzureVMCloudRetensionStrategy) template.getRetentionStrategy();
        assertThat(retentionStrategy.getIdleTerminationMinutes(), is(40L));
        assertThat(retentionStrategy.getSchedules(), hasSize(2));
        AgentSchedule workingHours = retentionStrategy.getSchedules().get(0);
        assertThat(workingHours.getDays(), is("Mon-Fri"));
        assertThat(workingHours.getFrom(), is("08:00"));
        assertThat(workingHours.getTo(), is("18:00"));
        assertThat(workingHours.getMinimumAgents(), is(2));
        assertThat(workingHours.getTimeZone(), is("Europe/London"));
        AgentSchedule always = retentionStrategy.getSchedules().get(1);
        assertThat(always.getMinimumAgents(), is(1));
        assertThat(always.getDays(), nullValue());

        assertThat(template.isShutdownOnIdle(), is(false));
        assertThat(template.isBootDiagnostics(), is(true));

        assertThat(template.getStorageAccountType(), is("Premium_LRS"));
        assertThat(template.getOsDiskStorageAccountType(), nullValue());
        assertThat(template.getEphemeralOSDisk().getPlacement(), is("NvmeDisk"));
        assertThat(((ConfidentialVM) template.getSecurityType()).getSecurityEncryptionType(), is("VMGuestStateOnly"));

        assertThat(template.isTemplateDisabled(), is(false));
        assertThat(template.getTemplateName(), is("azure"));

        assertThat(template.getUsageMode(), is(Node.Mode.NORMAL));
        assertThat(template.getUsePrivateIP(), is(true));

        assertThat(template.getVirtualMachineSize(), is("Standard_A2"));
    }

    /**
     * Output of {@code docs/migrate-jcasc.py} for configuration of a built-in Windows image written for the
     * format before operating system specific settings moved under {@code operatingSystem}.
     */
    @Test
    @ConfiguredWithCode("migrated.yaml")
    void importMigratedConfiguration(JenkinsConfiguredWithCodeRule r) {
        AzureVMCloud cloud = (AzureVMCloud) r.jenkins.clouds.get(0);
        AzureVMAgentTemplate template = cloud.getVmTemplates().get(0);

        assertThat(template.getOsType(), is("Windows"));
        assertThat(template.getOperatingSystem(), instanceOf(WindowsOSConfiguration.class));
        assertThat(template.isDisableWindowsUpdates(), is(true));
        assertThat(template.getAutoLogon().getScript(), is("Write-Output hello"));
        assertThat(template.isPreInstallSsh(), is(true));
        assertThat(((AzureSSHLauncher) template.getLauncher()).getSshConfig(), is("Port 22"));
        assertThat(template.getNoOfParallelJobs(), is(1));
        // managed identity was applied to built-in images before too
        assertThat(template.isEnableMSI(), is(true));
        assertThat(template.getJvmOptions(), nullValue());
        assertThat(template.getDoNotUseMachineIfInitFails(), is(true));
        ManagedOSDisk osDisk = new ManagedOSDisk();
        osDisk.setSize(40);
        assertThat(template.getOsDisk(), is(osDisk));
    }

    @Test
    @ConfiguredWithCode("remoteInitScript.yaml")
    void anInitScriptFromAUrlIsImportedAndExported(JenkinsConfiguredWithCodeRule r) throws Exception {
        AzureVMCloud cloud = (AzureVMCloud) r.jenkins.clouds.get(0);
        UrlInitScript script = (UrlInitScript) cloud.getVmTemplates().get(0).getInitScript();
        assertThat(script.getUrl(), is("https://example.com/init.sh"));
        assertThat(script.getCredentialsId(), is("init-script-token"));

        String exported = toYamlString(getJenkinsRoot(new ConfigurationContext(ConfiguratorRegistry.get()))
                .get("clouds"));
        assertThat(exported, containsString("initScript:\n"
                + "        remote:\n"
                + "          credentialsId: \"init-script-token\"\n"
                + "          url: \"https://example.com/init.sh\"\n"));
    }

    @Test
    @ConfiguredWithCode("advanced.yaml")
    void exportExportConfiguration(JenkinsConfiguredWithCodeRule r) throws Exception {
        ConfiguratorRegistry registry = ConfiguratorRegistry.get();
        ConfigurationContext context = new ConfigurationContext(registry);
        final CNode cloud = getJenkinsRoot(context).get("clouds");

        String exportedCloud = toYamlString(cloud);

        String expectedYaml = new String(Files.readAllBytes(Paths.get(getClass()
                .getResource("expectedAdvanced.yaml").toURI())));

        assertThat(exportedCloud, is(expectedYaml));
    }
}
