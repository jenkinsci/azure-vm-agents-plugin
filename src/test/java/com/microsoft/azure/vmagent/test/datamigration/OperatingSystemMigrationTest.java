package com.microsoft.azure.vmagent.test.datamigration;

import com.microsoft.azure.vmagent.image.AzureImage;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.image.GalleryImage;
import com.microsoft.azure.vmagent.image.ManagedImage;
import com.microsoft.azure.vmagent.image.MarketplaceImage;
import com.microsoft.azure.vmagent.image.VhdImage;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.AzureVMCloud;
import com.microsoft.azure.vmagent.BuiltInImages;
import com.microsoft.azure.vmagent.TemplateProperties;
import com.microsoft.azure.vmagent.builders.AdvancedImage;
import com.microsoft.azure.vmagent.builders.AdvancedImageBuilder;
import com.microsoft.azure.vmagent.builders.AzureVMTemplateBuilder;
import com.microsoft.azure.vmagent.launcher.AzureInboundLauncher;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.os.DomainJoin;
import com.microsoft.azure.vmagent.os.LinuxOSConfiguration;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.azure.vmagent.os.WindowsOSConfiguration;
import com.microsoft.azure.vmagent.osdisk.EphemeralOSDisk;
import com.microsoft.azure.vmagent.osdisk.ManagedOSDisk;
import com.microsoft.azure.vmagent.util.TemplateUtil;
import hudson.model.Items;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import hudson.util.ListBoxModel;
import java.util.List;
import java.util.Map;
import jenkins.model.JenkinsLocationConfiguration;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.commons.lang3.reflect.FieldUtils;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.jvnet.hudson.test.recipes.LocalData;
import com.microsoft.azure.vmagent.identity.UserAssignedIdentity;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;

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
        assertThat(template.getDoNotUseMachineIfInitFails(), is(true));
        // the deployment always applied managed identity to built-in images, so it is kept
        assertThat(template.isEnableMSI(), is(true));
        assertThat(template.getUserAssignedIdentity(), is(new UserAssignedIdentity("/subscriptions/x/uami")));
        // the flag moved to the Windows settings, and must not make the launcher look changed
        assertThat(((AzureSSHLauncher) template.getLauncher()).isPreInstallSsh(), is(false));
        Map<String, Object> properties = TemplateProperties.of(template);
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
        assertThat(template.getWindowsConfiguration().getAgentServiceCredentialsId(), is("agent-service"));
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
        // the ephemeral OS disk flag became the ephemeral OS disk's settings
        assertThat(template.getOsDisk(), is(new EphemeralOSDisk()));
        assertThat(templates(j).get("basic-linux").getOsDisk(), nullValue());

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
    void theOSDiskSettingsMoveToTheOSDisk(JenkinsRule j) {
        // as saved by 1150: the ephemeral OS disk's settings, and the size next to them
        EphemeralOSDisk ephemeral = new EphemeralOSDisk();
        ephemeral.setPlacement("NvmeDisk");
        ephemeral.setSize(40);
        assertThat(templates(j).get("basic-windows").getOsDisk(), is(ephemeral));

        ManagedOSDisk managed = new ManagedOSDisk();
        managed.setStorageAccountType("Premium_LRS");
        managed.setSize(50);
        assertThat(templates(j).get("advanced-windows").getOsDisk(), is(managed));
        assertThat(templates(j).get("advanced-windows").getEffectiveOsDiskStorageAccountType(), is("Premium_LRS"));
    }

    @Test
    @LocalData
    void migratedConfigurationIsSavedInTheNewFormat(JenkinsRule j) throws Exception {
        j.jenkins.save();
        String xml = Files.readString(j.jenkins.getRootDir().toPath().resolve("config.xml"), StandardCharsets.UTF_8);

        assertThat(xml, containsString("<configVersion>1</configVersion>"));
        assertThat(xml, containsString("com.microsoft.azure.vmagent.os.WindowsOSConfiguration"));
        assertThat(xml, not(containsString("<osType>")));
        assertThat(xml, not(containsString("<ephemeralOSDisk>")));
        assertThat(xml, not(containsString("<ephemeralOS")));
        assertThat(xml, not(containsString("<osDiskSize>")));
        assertThat(xml, containsString("<osDisk class=\"com.microsoft.azure.vmagent.osdisk.EphemeralOSDisk\">"));
        assertThat(xml, not(containsString("<disableWindowsUpdates>true</disableWindowsUpdates>\n          <autoLogon>")));

        // loading the migrated configuration again does not migrate it a second time
        AzureVMAgentTemplate template = templates(j).get("advanced-windows");
        AzureVMAgentTemplate reloaded = (AzureVMAgentTemplate) Items.XSTREAM2.fromXML(Items.XSTREAM2.toXML(template));
        assertThat(reloaded.getNoOfParallelJobs(), is(3));
        assertThat(reloaded.getOsType(), is("Windows"));
        assertThat(reloaded.isPreInstallSsh(), is(false));
        assertThat(reloaded.getWindowsConfiguration().getAgentServiceCredentialsId(), is("agent-service"));
    }

    @Test
    void builtInImageSettingsAreNotResetForNewTemplates(JenkinsRule j) {
        AzureVMAgentTemplate template = template("new", "linux", "basic", 4, null);
        template.setImage(new BuiltInImage("Ubuntu 24.04 LTS"));
        template.setEnableMSI(true);

        AzureVMAgentTemplate reloaded = (AzureVMAgentTemplate) Items.XSTREAM2.fromXML(Items.XSTREAM2.toXML(template));

        assertThat(reloaded.getNoOfParallelJobs(), is(4));
        assertThat(reloaded.isEnableMSI(), is(true));
        assertThat(reloaded.getOperatingSystem(), instanceOf(LinuxOSConfiguration.class));
        assertThat(TemplateProperties.of(reloaded).get("noOfParallelJobs"), is(4));
    }

    @Test
    void copyingABuiltInTemplateKeepsItsSettings(JenkinsRule j) {
        AzureVMAgentTemplate template = template("original", "windows", "basic", 4, "-Xmx1g");
        template.setImage(new BuiltInImage("Windows Server 2022"));
        template.setUserAssignedIdentity(new UserAssignedIdentity("/subscriptions/x/uami"));
        WindowsOSConfiguration windows = new WindowsOSConfiguration();
        windows.setDisableWindowsUpdates(true);
        DomainJoin domainJoin = new DomainJoin("example.com", "domain-join");
        windows.setDomainJoin(domainJoin);
        template.setOperatingSystem(windows);

        AzureVMAgentTemplate copy = new AzureVMTemplateBuilder(template).withName("copy").build();

        assertThat(copy.getImage(), is(new BuiltInImage("Windows Server 2022")));
        // a copy of its own
        assertThat(copy.getImage(), not(sameInstance(template.getImage())));
        assertThat(copy.getNoOfParallelJobs(), is(4));
        assertThat(copy.getJvmOptions(), is("-Xmx1g"));
        assertThat(copy.getUserAssignedIdentity(), is(new UserAssignedIdentity("/subscriptions/x/uami")));
        assertThat(copy.getOperatingSystem(), is(windows));
        assertThat(copy.getOperatingSystem(), not(sameInstance(windows)));
        // no launcher means SSH
        assertThat(copy.getLauncher(), instanceOf(AzureSSHLauncher.class));
    }

    @Test
    void builderOverridesApplyToACopiedTemplate(JenkinsRule j) {
        AzureVMAgentTemplate template = template("original", "linux", "advanced", 1, null);
        LinuxOSConfiguration linux = new LinuxOSConfiguration();
        linux.setExecuteInitScriptAsRoot(true);
        linux.setLicenseType("RHEL_BYOS");
        template.setOperatingSystem(linux);

        AzureVMTemplateBuilder builder = new AzureVMTemplateBuilder(template);
        AzureVMAgentTemplate first = builder.build();
        AzureVMAgentTemplate copy = builder
                .addNewAdvancedImageLike(template.getAdvancedImageInside())
                .withRunScriptAsRoot(false)
                .endAdvancedImage()
                .build();

        assertThat(copy.getExecuteInitScriptAsRoot(), is(false));
        // each template built gets its own copy
        assertThat(first.getExecuteInitScriptAsRoot(), is(true));
        assertThat(template.getExecuteInitScriptAsRoot(), is(true));
        // the builder has no method for it, so it comes from the copied template
        assertThat(copy.getLicenseType(), is("RHEL_BYOS"));
    }

    @Test
    void noLicenseTypeIsTheSameAsNone(JenkinsRule j) {
        LinuxOSConfiguration unset = new LinuxOSConfiguration();
        LinuxOSConfiguration none = new LinuxOSConfiguration();
        none.setLicenseType("None");

        assertThat(none.getLicenseType(), nullValue());
        assertThat(none, is(unset));
        assertThat(none.hashCode(), is(unset.hashCode()));
    }

    @Test
    void failingComesFromTheProvisioningState(JenkinsRule j) {
        AzureVMAgentTemplate template = template("status", "linux", "basic", 1, null);
        assertThat(template.isProvisioningFailing(), is(false));

        // cloud verification fails without status details
        template.retrieveTemplateProvisionStrategy().failure();
        assertThat(template.isProvisioningFailing(), is(true));

        template.setTemplateStatusDetails("old failure");
        template.retrieveTemplateProvisionStrategy().success();
        assertThat(template.isProvisioningFailing(), is(false));
    }

    @Test
    void inboundLauncherWarnsWithoutAPersistedJenkinsUrl(JenkinsRule j) {
        AzureInboundLauncher.DescriptorImpl descriptor =
                j.jenkins.getDescriptorByType(AzureInboundLauncher.DescriptorImpl.class);
        JenkinsLocationConfiguration.get().setUrl(null);
        assertThat(descriptor.isJenkinsUrlMissing(), is(true));
        JenkinsLocationConfiguration.get().setUrl("https://jenkins.example.com/");
        assertThat(descriptor.isJenkinsUrlMissing(), is(false));
    }

    @Test
    void agentServiceCredentialsOnlyApplyToCustomInboundWindowsTemplates(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = new AzureVMTemplateBuilder().build();
        WindowsOSConfiguration windows = new WindowsOSConfiguration();
        windows.setAgentServiceCredentialsId("agent-service");
        FieldUtils.writeField(template, "image", new MarketplaceImage("p", "o", "s"), true);
        template.setOperatingSystem(windows);
        FieldUtils.writeField(template, "launcher", new AzureInboundLauncher(), true);
        assertThat(template.getAgentServiceCredentialsId(), is("agent-service"));

        // hidden in the form, so not applied, but kept for switching back
        FieldUtils.writeField(template, "launcher", new AzureSSHLauncher(), true);
        assertThat(template.getAgentServiceCredentialsId(), nullValue());
        FieldUtils.writeField(template, "launcher", new AzureInboundLauncher(), true);
        FieldUtils.writeField(template, "image", new BuiltInImage(null), true);
        assertThat(template.getAgentServiceCredentialsId(), nullValue());
        FieldUtils.writeField(template, "image", new MarketplaceImage("p", "o", "s"), true);
        assertThat(template.getAgentServiceCredentialsId(), is("agent-service"));
    }

    @Test
    void theImageIsReadFromTheFieldsItWasSavedIn(JenkinsRule j) {
        assertThat(legacy("<imageTopLevelType>advanced</imageTopLevelType><imageReference><galleryName>images"
                        + "</galleryName><galleryImageDefinition>linux</galleryImageDefinition><galleryImageVersion>1.0.0"
                        + "</galleryImageVersion><galleryImageSpecialized>true</galleryImageSpecialized>"
                        + "<galleryResourceGroup>rg</galleryResourceGroup><publisher>left</publisher></imageReference>"),
                is(gallery()));
        // the type decides, over the settings of other kinds of image
        assertThat(legacy("<imageTopLevelType>advanced</imageTopLevelType><imageReference><uri>https://a.blob/x.vhd"
                        + "</uri><id>/images/x</id><type>CUSTOM_IMAGE</type></imageReference>"),
                is(new ManagedImage("/images/x")));
        assertThat(legacy("<imageTopLevelType>advanced</imageTopLevelType><imageReference><uri>https://a.blob/x.vhd"
                        + "</uri></imageReference>"),
                is(new VhdImage("https://a.blob/x.vhd")));
        MarketplaceImage marketplace = new MarketplaceImage("Canonical", "ubuntu", "24_04-lts");
        assertThat(legacy("<imageTopLevelType>advanced</imageTopLevelType><imageReference><publisher>Canonical"
                        + "</publisher><offer>ubuntu</offer><sku>24_04-lts</sku><version></version><type>REFERENCE"
                        + "</type></imageReference>"),
                is(marketplace));

        // a built-in image keeps its tools, and not the custom image left next to it
        BuiltInImage builtIn = new BuiltInImage("Windows Server 2022");
        builtIn.setInstallGit(true);
        builtIn.setInstallQemu(true);
        assertThat(legacy("<imageTopLevelType>basic</imageTopLevelType><builtInImage>Windows Server 2022"
                        + "</builtInImage><installGit>true</installGit><installQemu>true</installQemu>"
                        + "<imageReference><publisher>left</publisher></imageReference>"),
                is(builtIn));

        // saved before built-in images were offered
        assertThat(legacy(""), is(new BuiltInImage("Windows Server 2016")));
        assertThat(legacy("<imageReference><publisher>Canonical</publisher><offer>ubuntu</offer><sku>24_04-lts"
                        + "</sku></imageReference>"),
                is(marketplace));
    }

    @Test
    void copyingATemplateKeepsItsImage(JenkinsRule j) {
        AzureVMAgentTemplate template = template("original", "linux", "advanced", 1, null);
        template.setImage(gallery());

        AzureVMAgentTemplate copy = new AzureVMTemplateBuilder(template).withName("copy").build();
        assertThat(copy.getImage(), is(gallery()));
        AzureVMAgentTemplate like = new AzureVMTemplateBuilder().withName("like")
                .addNewAdvancedImageLike(template.getAdvancedImageInside()).endAdvancedImage().build();
        assertThat(like.getImage(), is(gallery()));

        // changing the copy in the builder doesn't change the template
        ((GalleryImage) template.getAdvancedImageInside().getImage()).setVersion("2.0.0");
        assertThat(template.getImage(), is(gallery()));

        // nor does changing what the builder made, or the image it was given
        AdvancedImageBuilder builder = new AdvancedImageBuilder().withImage(template.getImage());
        AdvancedImage built = builder.build();
        ((GalleryImage) built.getImage()).setVersion("3.0.0");
        ((GalleryImage) template.getImage()).setVersion("4.0.0");
        assertThat(builder.build().getImage(), is(gallery()));
        ((GalleryImage) template.getImage()).setVersion("1.0.0");

        // a built-in image is copied too
        AzureVMAgentTemplate builtIn = template("built-in", "linux", "basic", 1, null);
        BuiltInImage ubuntu = new BuiltInImage("Ubuntu 24.04 LTS");
        ubuntu.setInstallGit(true);
        builtIn.setImage(ubuntu);
        AzureVMAgentTemplate builtInLike = new AzureVMTemplateBuilder().withName("built-in-like")
                .addNewAdvancedImageLike(builtIn.getAdvancedImageInside()).endAdvancedImage().build();
        assertThat(builtInLike.getImage(), is(ubuntu));
    }

    @Test
    void aBuiltInImageGivenToTheAdvancedImageDecidesTheOperatingSystem(JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMTemplateBuilder().withName("windows")
                .withDisableWindowsUpdates(true)
                .addNewAdvancedImage().withImage(new BuiltInImage("Windows Server 2022")).endAdvancedImage()
                .build();
        assertThat(template.getOperatingSystem(), instanceOf(WindowsOSConfiguration.class));
        assertThat(template.isDisableWindowsUpdates(), is(true));
    }

    @Test
    void anAdvancedImageWithoutAnImageGivesTheDefaultImage(JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMTemplateBuilder().withName("default")
                .addNewAdvancedImage().withImage(null).endAdvancedImage()
                .build();
        assertThat(template.getImage(), is(new BuiltInImage(null)));
    }

    @Test
    void anAdvancedImageWithoutAnImageKeepsItsSettingsForTheDefaultImage(JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMTemplateBuilder().withName("default")
                .addNewAdvancedImage().withImage(null).withOsType(Constants.OS_TYPE_WINDOWS)
                .withRunScriptAsRoot(false).endAdvancedImage()
                .build();
        // the default image is Ubuntu, so the template is Linux, with the setting given
        assertThat(template.getOperatingSystem(), instanceOf(LinuxOSConfiguration.class));
        assertThat(((LinuxOSConfiguration) template.getOperatingSystem()).isExecuteInitScriptAsRoot(), is(false));
    }

    private static GalleryImage gallery() {
        GalleryImage gallery = new GalleryImage("rg", "images", "linux");
        gallery.setVersion("1.0.0");
        gallery.setSpecialized(true);
        return gallery;
    }

    /**
     * @param fields the image as templates saved it before they kept an {@link AzureImage}
     * @return the image of a template saved with those fields
     */
    private static AzureImage legacy(String fields) {
        String xml = Items.XSTREAM2.toXML(template("legacy", "linux", "basic", 1, null)).replaceFirst(
                "(?s)<image class=\"com.microsoft.azure.vmagent.image.BuiltInImage\">.*?</image>", fields);
        assertThat(xml, not(containsString("<image ")));
        return ((AzureVMAgentTemplate) Items.XSTREAM2.fromXML(xml)).getImage();
    }

    @Test
    void ubuntu2004IsReplacedWith2204(JenkinsRule j) {
        AzureVMAgentTemplate template = template("old-ubuntu", "linux", "basic", 1, null);
        // saved before the template kept an image, which is when Ubuntu 20.04 was offered
        String xml = Items.XSTREAM2.toXML(template).replaceFirst(
                "(?s)<image class=\"com.microsoft.azure.vmagent.image.BuiltInImage\">.*?</image>",
                "<imageTopLevelType>basic</imageTopLevelType><builtInImage>Ubuntu 20.04 LTS</builtInImage>");
        assertThat(xml, containsString("Ubuntu 20.04 LTS"));

        // saved configuration
        AzureVMAgentTemplate reloaded = (AzureVMAgentTemplate) Items.XSTREAM2.fromXML(xml);
        assertThat(reloaded.getImage(), is(new BuiltInImage("Ubuntu 22.04 LTS")));

        // the copy kept by an agent created with Ubuntu 20.04 no longer matches, so the pool replaces the agent
        AzureVMAgentTemplate current = (AzureVMAgentTemplate) Items.XSTREAM2.fromXML(xml);
        current.markCurrent();
        assertThat(TemplateUtil.checkSame(current, reloaded), is(false));
        AzureVMAgentTemplate newAgent = (AzureVMAgentTemplate) Items.XSTREAM2.fromXML(Items.XSTREAM2.toXML(current));
        assertThat(TemplateUtil.checkSame(current, newAgent), is(true));

        // the copy stays marked when the agent is saved again
        AzureVMAgentTemplate savedAgain = (AzureVMAgentTemplate) Items.XSTREAM2.fromXML(Items.XSTREAM2.toXML(reloaded));
        assertThat(savedAgain.getImage(), is(new BuiltInImage("Ubuntu 22.04 LTS")));
        assertThat(TemplateUtil.checkSame(current, savedAgain), is(false));

        // a custom image template that still holds the old built-in image keeps its agents
        String customXml = xml.replace("<imageTopLevelType>basic</imageTopLevelType>",
                "<imageTopLevelType>advanced</imageTopLevelType>");
        assertThat(customXml, containsString("advanced"));
        AzureVMAgentTemplate customAgent = (AzureVMAgentTemplate) Items.XSTREAM2.fromXML(customXml);
        AzureVMAgentTemplate customCurrent = (AzureVMAgentTemplate) Items.XSTREAM2.fromXML(customXml);
        customCurrent.markCurrent();
        assertThat(customAgent.isReplacedUbuntu2004(), is(false));
        assertThat(TemplateUtil.checkSame(customCurrent, customAgent), is(true));

        // Configuration as Code and the form
        assertThat(new BuiltInImage("Ubuntu 20.04 LTS").getName(), is("Ubuntu 22.04 LTS"));

        AzureVMAgentTemplate.DescriptorImpl descriptor =
                j.jenkins.getDescriptorByType(AzureVMAgentTemplate.DescriptorImpl.class);
        BuiltInImage.DescriptorImpl builtIn = j.jenkins.getDescriptorByType(BuiltInImage.DescriptorImpl.class);
        ListBoxModel offered = builtIn.getNameItems(null);
        assertThat(offered.get(0).value, is("Ubuntu 26.04 LTS"));
        List<String> values = offered.stream().map(option -> option.value).toList();
        assertThat(values, not(hasItem("Ubuntu 20.04 LTS")));
        assertThat(values, not(hasItem("Windows Server 2016")));
        assertThat(new AzureVMTemplateBuilder().build().getImage(), is(new BuiltInImage("Ubuntu 26.04 LTS")));

        // still shown, and selected, for a template that uses Windows Server 2016
        template.setImage(new BuiltInImage("Windows Server 2016"));
        ListBoxModel.Option windows2016 = builtIn.getNameItems(template.getImage()).stream()
                .filter(option -> option.value.equals("Windows Server 2016")).findFirst().orElseThrow();
        assertThat(windows2016.selected, is(true));
        assertThat(windows2016.name, containsString("no longer supported"));
        assertThat(BuiltInImages.PROPERTIES.keySet(), hasItem("Ubuntu 26.04 LTS"));
    }

    private static AzureVMAgentTemplate template(String name, String labels, String imageTopLevelType,
                                                 int executors, String jvmOptions) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(name, null, null, null,
                "basic".equals(imageTopLevelType) ? new BuiltInImage(null) : new MarketplaceImage("p", "o", "s"));
        template.setLabels(labels);
        template.setNoOfParallelJobs(executors);
        template.setJvmOptions(jvmOptions);
        return template;
    }

    private static Map<String, AzureVMAgentTemplate> templates(JenkinsRule j) {
        AzureVMCloud cloud = (AzureVMCloud) j.jenkins.clouds.get(0);
        return cloud.getVmTemplates().stream()
                .collect(Collectors.toMap(AzureVMAgentTemplate::getTemplateName, Function.identity()));
    }
}
