package com.microsoft.azure.vmagent.test.datamigration;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.AzureVMCloud;
import com.microsoft.azure.vmagent.launcher.AzureInboundLauncher;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.os.LinuxOSConfiguration;
import com.microsoft.azure.vmagent.os.WindowsOSConfiguration;
import hudson.model.Items;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.jvnet.hudson.test.recipes.LocalData;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

/**
 * Templates saved before the operating system specific settings moved into
 * {@link AzureVMAgentTemplate#getOperatingSystem()} keep working.
 */
@WithJenkins
class OperatingSystemMigrationTest {

    @Test
    @LocalData
    void builtInWindowsImage(JenkinsRule j) {
        AzureVMAgentTemplate template = templates(j).get("basic-windows");

        // the built-in image decides the operating system, not the osType of the hidden advanced form
        assertThat(template.getOsType(), is("Windows"));
        WindowsOSConfiguration windows = (WindowsOSConfiguration) template.getOperatingSystem();
        assertThat(windows.isDisableWindowsUpdates(), is(true));
        assertThat(windows.getAutoLogon().getScript(), is("Write-Output hello"));
        assertThat(windows.getDomainJoin().getDomainName(), is("example.com"));
        assertThat(windows.getDomainJoin().getOuPath(), is("OU=Agents,DC=example,DC=com"));
        assertThat(windows.getDomainJoin().getCredentialsId(), is("domain-join"));
        assertThat(windows.getLicenseType(), is("Windows_Server"));
        assertThat(template.isDisableWindowsUpdates(), is(true));
        assertThat(template.isAutoLogonEnabled(), is(true));
        assertThat(template.getDomainName(), is("example.com"));
        assertThat(template.getLicenseType(), is("Windows_Server"));
        assertThat(template.getExecuteInitScriptAsRoot(), is(false));

        // settings that built-in images used to ignore keep their effective values
        assertThat(template.getNoOfParallelJobs(), is(1));
        assertThat(template.getJvmOptions(), nullValue());
        assertThat(template.isEnableMSI(), is(false));
        assertThat(template.isEnableUAMI(), is(false));
        assertThat(template.getUamiID(), nullValue());
        assertThat(template.getDoNotUseMachineIfInitFails(), is(true));
        Map<String, Object> properties = AzureVMAgentTemplate.getTemplateProperties(template);
        assertThat(properties.get("osType"), is("Windows"));
        assertThat(properties.get("noOfParallelJobs"), is(1));
        assertThat(properties.get("disableWindowsUpdates"), is(true));
    }

    @Test
    @LocalData
    void builtInLinuxImage(JenkinsRule j) {
        AzureVMAgentTemplate template = templates(j).get("basic-linux");

        assertThat(template.getOsType(), is("Linux"));
        LinuxOSConfiguration linux = (LinuxOSConfiguration) template.getOperatingSystem();
        // built-in images always ran the initialization script as root
        assertThat(linux.isExecuteInitScriptAsRoot(), is(true));
        assertThat(template.getExecuteInitScriptAsRoot(), is(true));
        assertThat(template.isDisableWindowsUpdates(), is(false));
        assertThat(template.getNoOfParallelJobs(), is(1));
        assertThat(template.getDoNotUseMachineIfInitFails(), is(true));
    }

    @Test
    @LocalData
    void customWindowsImage(JenkinsRule j) {
        AzureVMAgentTemplate template = templates(j).get("advanced-windows");

        assertThat(template.getOsType(), is("Windows"));
        WindowsOSConfiguration windows = (WindowsOSConfiguration) template.getOperatingSystem();
        assertThat(windows.isDisableWindowsUpdates(), is(true));
        assertThat(windows.isPreInstallSsh(), is(false));
        assertThat(windows.getAutoLogon(), nullValue());
        assertThat(windows.getAgentServiceCredentialsId(), is("agent-service"));
        assertThat(windows.getLicenseType(), is("Windows_Client"));
        assertThat(template.isPreInstallSsh(), is(false));
        assertThat(template.getAgentServiceCredentialsId(), is("agent-service"));
        assertThat(((AzureSSHLauncher) template.getLauncher()).getSshConfig(), is("Port 2222"));

        // unchanged for custom images
        assertThat(template.getNoOfParallelJobs(), is(3));
        assertThat(template.getJvmOptions(), is("-Xmx2g"));
        assertThat(template.isEnableMSI(), is(true));
        assertThat(template.getDoNotUseMachineIfInitFails(), is(false));
    }

    @Test
    @LocalData
    void customLinuxImage(JenkinsRule j) {
        AzureVMAgentTemplate template = templates(j).get("advanced-linux");

        assertThat(template.getOsType(), is("Linux"));
        LinuxOSConfiguration linux = (LinuxOSConfiguration) template.getOperatingSystem();
        assertThat(linux.isExecuteInitScriptAsRoot(), is(false));
        assertThat(linux.getLicenseType(), is("RHEL_BYOS"));
        assertThat(template.getLauncher(), instanceOf(AzureInboundLauncher.class));
        // Windows settings saved on a Linux template are dropped
        assertThat(template.isDisableWindowsUpdates(), is(false));
        assertThat(template.getDomainName(), nullValue());
        assertThat(template.getNoOfParallelJobs(), is(2));
    }

    @Test
    @LocalData
    void migratedConfigurationIsSavedInTheNewFormat(JenkinsRule j) throws Exception {
        j.jenkins.save();
        String xml = Files.readString(j.jenkins.getRootDir().toPath().resolve("config.xml"), StandardCharsets.UTF_8);

        assertThat(xml, containsString("<configVersion>1</configVersion>"));
        assertThat(xml, containsString("com.microsoft.azure.vmagent.os.WindowsOSConfiguration"));
        assertThat(xml, not(containsString("<osType>")));
        assertThat(xml, not(containsString("<disableWindowsUpdates>true</disableWindowsUpdates>\n          <autoLogon>")));

        // loading the migrated configuration again does not migrate it a second time
        AzureVMAgentTemplate template = templates(j).get("advanced-windows");
        AzureVMAgentTemplate reloaded = (AzureVMAgentTemplate) Items.XSTREAM2.fromXML(Items.XSTREAM2.toXML(template));
        assertThat(reloaded.getNoOfParallelJobs(), is(3));
        assertThat(reloaded.getOsType(), is("Windows"));
        assertThat(reloaded.isPreInstallSsh(), is(false));
        assertThat(reloaded.getAgentServiceCredentialsId(), is("agent-service"));
    }

    @Test
    void builtInImageSettingsAreNotResetForNewTemplates(JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(
                "new", null, "linux", null, null, null, null, null, null, null, null, "4",
                null, "basic", null, null, null, null, null, null, null, null, null, null, null,
                null, false);
        template.setBuiltInImage("Ubuntu 24.04 LTS");
        template.setEnableMSI(true);

        AzureVMAgentTemplate reloaded = (AzureVMAgentTemplate) Items.XSTREAM2.fromXML(Items.XSTREAM2.toXML(template));

        assertThat(reloaded.getNoOfParallelJobs(), is(4));
        assertThat(reloaded.isEnableMSI(), is(true));
        assertThat(reloaded.getOperatingSystem(), instanceOf(LinuxOSConfiguration.class));
        assertThat(AzureVMAgentTemplate.getTemplateProperties(reloaded).get("noOfParallelJobs"), is(4));
    }

    private static Map<String, AzureVMAgentTemplate> templates(JenkinsRule j) {
        AzureVMCloud cloud = (AzureVMCloud) j.jenkins.clouds.get(0);
        return cloud.getVmTemplates().stream()
                .collect(Collectors.toMap(AzureVMAgentTemplate::getTemplateName, Function.identity()));
    }
}
