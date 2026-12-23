package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.builders.AzureVMCloudBuilder;
import com.microsoft.azure.vmagent.builders.AzureVMTemplateBuilder;
import com.microsoft.azure.vmagent.identity.UserAssignedIdentity;
import com.microsoft.azure.vmagent.image.AzureImage;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.image.ManagedImage;
import com.microsoft.azure.vmagent.launcher.AzureInboundLauncher;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.os.LinuxOSConfiguration;
import com.microsoft.azure.vmagent.os.WindowsOSConfiguration;
import com.microsoft.azure.vmagent.osdisk.EphemeralOSDisk;
import com.microsoft.azure.vmagent.osdisk.ManagedOSDisk;
import com.microsoft.azure.vmagent.osdisk.OSDisk;
import com.microsoft.azure.vmagent.resources.ExistingResourceGroup;
import com.microsoft.azure.vmagent.resources.ExistingStorageAccount;
import com.microsoft.azure.vmagent.resources.NewResourceGroup;
import com.microsoft.azure.vmagent.resources.NewStorageAccount;
import com.microsoft.azure.vmagent.security.ConfidentialVM;
import com.microsoft.azure.vmagent.security.TrustedLaunch;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.azure.vmagent.util.XStreamDeserializable;
import jenkins.model.Jenkins;
import org.apache.commons.lang3.reflect.FieldUtils;
import org.apache.commons.lang3.reflect.MethodUtils;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

/**
 * The settings of a template and a cloud that are views over the fields they store, and the defaults of templates.
 */
@WithJenkins
class TemplateSettingsTest {

    @Test
    void storageAccountWithoutTypeUsesTheExistingName(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template(new BuiltInImage(null));
        // older configuration has only the name of the account it uses
        FieldUtils.writeField(template, "storageAccount", null, true);
        FieldUtils.writeField(template, "existingStorageAccountName", "existingacct", true);
        FieldUtils.writeField(template, "useEntraIdForStorageAccount", true, true);
        MethodUtils.invokeMethod(template, true, "readResolve");

        ExistingStorageAccount account = (ExistingStorageAccount) template.getStorageAccount();
        assertThat(account.getName(), is("existingacct"));
        assertThat(account.isUseEntraId(), is(true));
    }

    @Test
    void resourceGroupWithoutTypeUsesTheExistingName(JenkinsRule j) throws Exception {
        AzureVMCloud cloud = new AzureVMCloud("azure", "credentials", new NewResourceGroup("unused"));
        FieldUtils.writeField(cloud, "resourceGroup", null, true);
        FieldUtils.writeField(cloud, "existingResourceGroupName", "existing-rg", true);
        MethodUtils.invokeMethod(cloud, true, "readResolve");

        assertThat(cloud.getResourceGroup(), is(new ExistingResourceGroup("existing-rg")));
    }

    @Test
    void anAccountSavedWithOnlyItsNameIsKeptWhateverItsType(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template(new BuiltInImage(null));
        // the oldest configuration has a single name, and the type was not used with it
        FieldUtils.writeField(template, "storageAccount", null, true);
        FieldUtils.writeField(template, "storageAccountName", "oldstore", true);
        FieldUtils.writeField(template, "storageAccountNameReferenceType", "existing", true);
        MethodUtils.invokeMethod(template, true, "readResolve");

        assertThat(template.getStorageAccount(), instanceOf(NewStorageAccount.class));
        assertThat(template.getStorageAccountName(), is("oldstore"));
    }

    @Test
    void anExistingResourceGroupWithoutANameStaysExisting(JenkinsRule j) throws Exception {
        AzureVMCloud cloud = new AzureVMCloud("azure", "credentials", new NewResourceGroup("unused"));
        FieldUtils.writeField(cloud, "resourceGroup", null, true);
        FieldUtils.writeField(cloud, "resourceGroupReferenceType", "existing", true);
        MethodUtils.invokeMethod(cloud, true, "readResolve");

        // which verification reports, rather than deploying to a new group
        assertThat(cloud.getResourceGroup(), is(new ExistingResourceGroup(null)));
        assertThat(cloud.isNewResourceGroup(), is(false));
    }

    @Test
    void theSecurityTypeAndIdentitySavedAsSeparateSettingsAreRead(JenkinsRule j) {
        String saved = Jenkins.XSTREAM2.toXML(template(new BuiltInImage(null)));
        // as written before the security type and the identity had types of their own
        AzureVMAgentTemplate confidential = (AzureVMAgentTemplate) Jenkins.XSTREAM2.fromXML(saved.replace(
                "</templateName>", "</templateName><trustedLaunch>true</trustedLaunch><confidentialVM>"
                        + "<securityEncryptionType>DiskWithVMGuestState</securityEncryptionType></confidentialVM>"
                        + "<enableUAMI>true</enableUAMI><uamiID>/subscriptions/x/uami</uamiID>"));
        ConfidentialVM expected = new ConfidentialVM();
        expected.setSecurityEncryptionType(ConfidentialVM.DISK_WITH_VM_GUEST_STATE);
        assertThat(confidential.getSecurityType(), is(expected));
        assertThat(confidential.getUserAssignedIdentity(), is(new UserAssignedIdentity("/subscriptions/x/uami")));

        AzureVMAgentTemplate trusted = (AzureVMAgentTemplate) Jenkins.XSTREAM2.fromXML(saved.replace(
                "</templateName>", "</templateName><trustedLaunch>true</trustedLaunch>"
                        + "<enableUAMI>false</enableUAMI><uamiID>/subscriptions/x/unused</uamiID>"));
        assertThat(trusted.getSecurityType(), is(new TrustedLaunch()));
        assertThat(trusted.getUserAssignedIdentity(), nullValue());

        // and written again in the new form only
        String resaved = Jenkins.XSTREAM2.toXML(confidential);
        assertThat(resaved, not(containsString("trustedLaunch")));
        assertThat(resaved, not(containsString("<confidentialVM>")));
        assertThat(resaved, not(containsString("uamiID")));
        assertThat(resaved, containsString(
                "<securityType class=\"com.microsoft.azure.vmagent.security.ConfidentialVM\">"));
    }

    /**
     * Jenkins can be told to skip transient fields that aren't marked as read, and is to do so by default.
     */
    @Test
    void theFieldsReadFromOlderSettingsAreMarkedAsRead(JenkinsRule j) {
        for (Class<?> type : List.of(AzureVMAgentTemplate.class, AzureVMCloud.class)) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isTransient(field.getModifiers())
                        && field.isAnnotationPresent(Deprecated.class)) {
                    assertThat(type.getSimpleName() + "." + field.getName(),
                            field.isAnnotationPresent(XStreamDeserializable.class), is(true));
                }
            }
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void olderSettingsWithOnlyAnExistingResourceGroupKeepIt(JenkinsRule j) throws Exception {
        AzureVMCloud cloud = new AzureVMCloud("azure", "credentials", "5", "1200", null, null, "existing-rg", null);
        assertThat(cloud.getResourceGroup(), is(new ExistingResourceGroup("existing-rg")));

        AzureVMCloud copy = new AzureVMCloudBuilder(cloud).build();
        assertThat(copy.getResourceGroup(), is(new ExistingResourceGroup("existing-rg")));
        assertThat(new AzureVMCloudBuilder().withCloudName("new").build().getResourceGroupName(),
                is(Constants.DEFAULT_RESOURCE_GROUP_NAME));
    }

    @Test
    void negativeVirtualMachineLimitKeepsTheDefault(JenkinsRule j) {
        AzureVMCloud cloud = new AzureVMCloud("azure", "credentials", null);
        cloud.setMaxVirtualMachinesLimit(-1);
        assertThat(cloud.getMaxVirtualMachinesLimit(), is(Constants.DEFAULT_MAX_VM_LIMIT));
        cloud.setMaxVirtualMachinesLimit(0);
        assertThat(cloud.getEffectiveCloudMaxVirtualMachinesLimit(), is(Integer.MAX_VALUE));
    }

    @Test
    void generatedStorageAccountNameIsKept(JenkinsRule j) {
        AzureVMAgentTemplate template = template(new BuiltInImage(null));
        AzureVMCloud cloud = new AzureVMCloud("azure", "credentials", new NewResourceGroup("agents"));
        cloud.setVmTemplates(List.of(template));
        String generated = AzureVMAgentTemplate.generateUniqueStorageAccountName("agents", "linux");
        assertThat(template.getStorageAccountName(), is(generated));

        // shown in the form, so that renaming the template keeps the account
        assertThat(template.getStorageAccount(), is(new NewStorageAccount(generated)));
    }

    @Test
    void theBuilderKeepsTheSizeOfAnEphemeralDisk(JenkinsRule j) {
        EphemeralOSDisk disk = new EphemeralOSDisk();
        disk.setPlacement("NvmeDisk");
        disk.setSize(40);
        assertThat(new AzureVMTemplateBuilder().withEphemeralOSDisk(disk).build().getOsDisk(), is(disk));
        // unless another size is given
        assertThat(new AzureVMTemplateBuilder().withEphemeralOSDisk(disk).withOsDiskSize(64).build().getOsDiskSize(),
                is(64));
    }

    @Test
    void templatesThatShareAnEphemeralDiskKeepTheirOwnSize(JenkinsRule j) {
        EphemeralOSDisk shared = new EphemeralOSDisk();
        shared.setPlacement("NvmeDisk");
        OSDisk first = OSDisk.of(shared, 40, null);
        OSDisk second = OSDisk.of(shared, 64, null);
        assertThat(first.getSize(), is(40));
        assertThat(second.getSize(), is(64));
        assertThat(((EphemeralOSDisk) first).getPlacement(), is("NvmeDisk"));
    }

    @Test
    void osDiskTypeIsOnlyWhatIsConfigured(JenkinsRule j) {
        AzureVMAgentTemplate template = template(new BuiltInImage(null));
        template.setStorageAccountType("Premium_LRS");
        assertThat(template.getOsDiskStorageAccountType(), nullValue());
        assertThat(template.getEffectiveOsDiskStorageAccountType(), is("Premium_LRS"));

        ManagedOSDisk osDisk = new ManagedOSDisk();
        osDisk.setStorageAccountType("Standard_LRS");
        template.setOsDisk(osDisk);
        assertThat(template.getOsDiskStorageAccountType(), is("Standard_LRS"));
        assertThat(template.getEffectiveOsDiskStorageAccountType(), is("Standard_LRS"));
    }

    @Test
    void builtInImageDecidesTheOperatingSystemAndLauncher(JenkinsRule j) {
        AzureVMAgentTemplate template = template(new BuiltInImage(Constants.WINDOWS_SERVER_2022));
        assertThat(template.getOperatingSystem(), instanceOf(WindowsOSConfiguration.class));

        template.setImage(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        assertThat(template.getOperatingSystem(), instanceOf(LinuxOSConfiguration.class));
        assertThat(template.getExecuteInitScriptAsRoot(), is(true));

        // settings of the wrong operating system are replaced
        template.setOperatingSystem(new WindowsOSConfiguration());
        assertThat(template.getOperatingSystem(), instanceOf(LinuxOSConfiguration.class));

        // built-in images are launched over SSH
        template.setLauncher(new AzureInboundLauncher());
        assertThat(template.getLauncher(), is(new AzureSSHLauncher()));

        AzureVMAgentTemplate custom = template(new ManagedImage("/subscriptions/x/images/y"));
        AzureSSHLauncher ssh = new AzureSSHLauncher();
        ssh.setSshConfig("Port 2222");
        custom.setLauncher(ssh);
        custom.setOperatingSystem(new WindowsOSConfiguration());
        assertThat(custom.getOperatingSystem(), instanceOf(WindowsOSConfiguration.class));
        custom.setImage(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        // the SSH settings still apply, as they can be set with Configuration as Code
        assertThat(custom.getLauncher(), is(ssh));
        assertThat(custom.getOperatingSystem(), instanceOf(LinuxOSConfiguration.class));
    }

    @Test
    void builderKeepsMaximumDeploymentSize(JenkinsRule j) {
        // no limit, as before templates defaulted to 10
        assertThat(new AzureVMTemplateBuilder().build().getMaximumDeploymentSize(), is(0));

        AzureVMAgentTemplate template = template(new BuiltInImage(null));
        template.setMaximumDeploymentSize(5);
        assertThat(new AzureVMTemplateBuilder(template).build().getMaximumDeploymentSize(), is(5));
    }

    private static AzureVMAgentTemplate template(AzureImage image) {
        return new AzureVMAgentTemplate("linux", "East US", "Standard_D2s_v5", "admin", image);
    }
}
