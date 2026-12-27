package com.microsoft.azure.vmagent.ui;

import com.microsoft.azure.vmagent.AutoLogon;
import com.microsoft.azure.vmagent.initscript.InlineInitScript;
import com.microsoft.azure.vmagent.initscript.UrlInitScript;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.DataDisk;
import com.microsoft.azure.vmagent.AzureVMCloud;
import com.microsoft.azure.vmagent.AzureVMCloudBaseRetentionStrategy;
import com.microsoft.azure.vmagent.AzureVMCloudOnceRetentionStrategy;
import com.microsoft.azure.vmagent.AzureVMCloudPoolRetentionStrategy;
import com.microsoft.azure.vmagent.AzureVMCloudRetensionStrategy;
import com.microsoft.azure.vmagent.Messages;
import com.microsoft.azure.vmagent.TemplatesTab;
import com.microsoft.azure.vmagent.launcher.AzureInboundLauncher;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.scaleset.UniformScaleSet;
import com.microsoft.azure.vmagent.os.DomainJoin;
import com.microsoft.azure.vmagent.os.LinuxOSConfiguration;
import com.microsoft.azure.vmagent.schedule.AgentSchedule;
import com.microsoft.azure.vmagent.os.WindowsOSConfiguration;
import com.microsoft.azure.vmagent.osdisk.EphemeralOSDisk;
import com.microsoft.azure.vmagent.osdisk.ManagedOSDisk;
import com.microsoft.azure.vmagent.resources.ExistingStorageAccount;
import com.microsoft.azure.vmagent.resources.NewResourceGroup;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.azure.vmagent.identity.UserAssignedIdentity;
import com.microsoft.azure.vmagent.security.ConfidentialVM;
import com.microsoft.azure.vmagent.security.StandardSecurity;
import com.microsoft.azure.vmagent.security.TrustedLaunch;
import com.cloudbees.jenkins.plugins.sshcredentials.impl.BasicSSHUserPrivateKey;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.util.FormValidation;
import jenkins.model.Jenkins;
import java.util.List;
import org.htmlunit.html.HtmlButton;
import org.htmlunit.html.HtmlCheckBoxInput;
import org.htmlunit.html.HtmlElement;
import org.htmlunit.html.HtmlForm;
import org.htmlunit.html.HtmlInput;
import org.htmlunit.html.HtmlPage;
import org.htmlunit.html.HtmlSelect;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.jvnet.hudson.test.recipes.LocalData;
import hudson.model.Node;
import java.util.ArrayList;
import org.htmlunit.html.DomNode;
import org.htmlunit.util.NameValuePair;
import org.htmlunit.WebRequest;
import org.htmlunit.HttpMethod;
import java.net.URL;
import java.nio.file.Files;
import java.util.function.Consumer;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

/**
 * Saving the agent template form keeps the operating system specific settings.
 */
@WithJenkins
class TemplateConfigFormTest {

    @Test
    @LocalData
    void dataDiskTypesRoundTrip(JenkinsRule j) throws Exception {
        com.microsoft.azure.vmagent.disktype.PremiumSSD zoneRedundant =
                new com.microsoft.azure.vmagent.disktype.PremiumSSD();
        zoneRedundant.setDiskCache("ReadWrite");
        zoneRedundant.setZoneRedundant(true);
        com.microsoft.azure.vmagent.disktype.UltraDisk ultra = new com.microsoft.azure.vmagent.disktype.UltraDisk();
        ultra.setIops(5000);
        com.microsoft.azure.vmagent.disktype.PremiumSSDv2 premiumV2 =
                new com.microsoft.azure.vmagent.disktype.PremiumSSDv2();
        premiumV2.setIops(4000);
        premiumV2.setThroughputMBps(200);
        List<DataDisk> disks = new java.util.ArrayList<>();
        for (com.microsoft.azure.vmagent.disktype.DataDiskType type : List.of(zoneRedundant, ultra, premiumV2,
                new com.microsoft.azure.vmagent.disktype.UltraDisk())) {
            DataDisk disk = new DataDisk(64);
            disk.setDiskType(type);
            disks.add(disk);
        }
        template(j, "advanced-linux").setDataDisks(disks);

        submit(j, "advanced-linux");

        // each type with its own settings, and the performance left blank kept blank
        List<DataDisk> after = template(j, "advanced-linux").getDataDisks();
        assertThat(after, is(disks));
        assertThat(after.get(0).getDiskType().getSku(), is("Premium_ZRS"));
        assertThat(after.get(1).getDiskType().getThroughputMBps(), nullValue());
        assertThat(after.get(3).getDiskType().getIops(), nullValue());
    }

    @Test
    @LocalData
    void customWindowsImageRoundTrip(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate before = template(j, "advanced-windows");

        submit(j, "advanced-windows");

        AzureVMAgentTemplate after = template(j, "advanced-windows");
        assertThat(after.getOperatingSystem(), instanceOf(WindowsOSConfiguration.class));
        assertThat(after.getOperatingSystem(), is(before.getOperatingSystem()));
        assertThat(after.isPreInstallSsh(), is(false));
        assertThat(after.getWindowsConfiguration().getAgentServiceCredentialsId(), is("agent-service"));
        assertThat(after.getLicenseType(), is("Windows_Client"));
        assertThat(after.getNoOfParallelJobs(), is(3));
        assertThat(after.getJvmOptions(), is("-Xmx2g"));
        assertThat(((AzureSSHLauncher) after.getLauncher()).getSshConfig(), is("Port 2222"));
    }

    @Test
    @LocalData
    void builtInWindowsImageRoundTrip(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate before = template(j, "basic-windows");

        submit(j, "basic-windows");

        AzureVMAgentTemplate after = template(j, "basic-windows");
        assertThat(after.getOperatingSystem(), is(before.getOperatingSystem()));
        assertThat(after.getDomainName(), is("example.com"));
        assertThat(after.getDomainOUPath(), is("OU=Agents,DC=example,DC=com"));
        assertThat(after.getDomainJoinCredentialsId(), is("domain-join"));
        assertThat(after.getAutoLogon().getScript(), is("Write-Output hello"));
        assertThat(after.isDisableWindowsUpdates(), is(true));
    }

    @Test
    @LocalData
    void customLinuxImageRoundTrip(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate before = template(j, "advanced-linux");

        submit(j, "advanced-linux");

        AzureVMAgentTemplate after = template(j, "advanced-linux");
        assertThat(after.getOperatingSystem(), instanceOf(LinuxOSConfiguration.class));
        assertThat(after.getOperatingSystem(), is(before.getOperatingSystem()));
        assertThat(after.getExecuteInitScriptAsRoot(), is(false));
        assertThat(after.getLicenseType(), is("RHEL_BYOS"));
        assertThat(after.isBootDiagnostics(), is(true));
    }

    @Test
    @LocalData
    void builtInImageSelectsTheOperatingSystem(JenkinsRule j) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo("cloud/azure/template/advanced-linux/");
            HtmlForm form = page.getFormByName("config");
            HtmlSelect os = page.querySelector(".azure-vm-operating-system select.dropdownList");
            assertThat(os.isDisabled(), is(false));
            assertThat(os.getSelectedOptions().get(0).getText(), is("Linux"));

            HtmlElement launcher = page.querySelector(".azure-vm-launcher");
            assertThat(launcher.hasAttribute("hidden"), is(false));

            HtmlSelect imageType = page.querySelector(".azure-vm-image select.dropdownList");
            imageType.setSelectedAttribute(imageType.getOptionByText("Built-in image"), true);
            wc.waitForBackgroundJavaScript(1000);
            HtmlSelect builtInImage = page.querySelector(".azure-vm-built-in-image select");
            HtmlElement docker = page.querySelector(".azure-vm-built-in-image-docker");
            builtInImage.setSelectedAttribute("Ubuntu 24.04 LTS", true);
            wc.waitForBackgroundJavaScript(1000);
            assertThat(docker.hasAttribute("hidden"), is(false));
            builtInImage.setSelectedAttribute("Windows Server 2022", true);
            wc.waitForBackgroundJavaScript(1000);
            // Docker is only installed on Ubuntu
            assertThat(docker.hasAttribute("hidden"), is(true));

            assertThat(os.getSelectedOptions().get(0).getText(), is("Windows"));
            assertThat(os.isDisabled(), is(true));
            // built-in images are always launched over SSH
            assertThat(launcher.hasAttribute("hidden"), is(true));
            // and install Java, so an empty init script is not warned about
            assertThat(form.getAttribute("class"), containsString("azure-vm-template--built-in"));
            assertThat(page.querySelector(".azure-vm-init-script-entry"), notNullValue());

            j.submit(form);
        }

        AzureVMAgentTemplate after = template(j, "advanced-linux");
        assertThat(after.getOsType(), is("Windows"));
        assertThat(after.getOperatingSystem(), instanceOf(WindowsOSConfiguration.class));
        assertThat(after.isPreInstallSsh(), is(true));
    }

    @Test
    @LocalData
    void theTemplateListShowsEachTemplateAsACard(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate linux = template(j, "advanced-linux");
        linux.setTemplateDesc("Builds the <web> front end");
        linux.setLabels("linux docker");
        linux.setUsageMode(Node.Mode.EXCLUSIVE);
        template(j, "basic-linux").setTemplateDisabled(true);
        template(j, "advanced-windows").setScaleSet(new UniformScaleSet("agents-vmss"));

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage list = wc.goTo("cloud/azure/templates");
            assertThat(list.querySelectorAll(".azure-vm-template-card").size(), is(4));

            HtmlElement card = list.querySelector("#template_advanced-linux");
            // the description, escaped
            assertThat(card.querySelector(".azure-vm-template-card__description").getTextContent(),
                    is("Builds the <web> front end"));
            // each label is a chip that links to its page, and the template is only used for jobs with them
            List<String> chips = new ArrayList<>();
            for (DomNode chip : card.querySelectorAll(".azure-vm-template-card__labels a.azure-vm-template-chip")) {
                chips.add(chip.getTextContent() + " " + ((HtmlElement) chip).getAttribute("href"));
            }
            assertThat(chips, is(List.of("docker " + j.contextPath + "/label/docker/",
                    "linux " + j.contextPath + "/label/linux/")));
            assertThat(card.querySelector(".azure-vm-template-chip--muted"), nullValue());
            assertThat(card.querySelector(".azure-vm-template-card__details").getTextContent(),
                    containsString(linux.getVirtualMachineSize()));
            // in the menu of more actions, a template until it is opened
            assertThat(list.getWebResponse().getContentAsString(),
                    containsString("template/advanced-linux/doDelete\""));

            HtmlElement windows = list.querySelector("#template_basic-windows");
            assertThat(windows.querySelector(".azure-vm-template-chip--muted"), notNullValue());
            assertThat(windows.querySelector(".azure-vm-template-card__description"), nullValue());

            // the scale set, not the size and region of virtual machines the template doesn't create
            String scaleSet = list.querySelector("#template_advanced-windows .azure-vm-template-card__details")
                    .getTextContent();
            assertThat(scaleSet, containsString("Scale set agents-vmss"));
            assertThat(scaleSet, not(containsString(template(j, "advanced-windows").getVirtualMachineSize())));

            // opening a menu is not a change to save
            HtmlElement controls = card.querySelector(".azure-vm-template-card__controls");
            assertThat(controls.getAttribute("class"), containsString("ignore-dirty-panel"));

            HtmlElement disabled = list.querySelector("#template_basic-linux");

            assertThat(disabled.querySelector(".azure-vm-template-card--disabled"), notNullValue());
            assertThat(disabled.querySelector(".jenkins-badge").getTextContent(), containsString("Disabled"));
        }
    }

    @Test
    @LocalData
    void theTemplatesCanBeReordered(JenkinsRule j) throws Exception {
        AzureVMCloud cloud = (AzureVMCloud) j.jenkins.getCloud("azure");
        assertThat(names(cloud), contains("basic-windows", "basic-linux", "advanced-windows", "advanced-linux"));

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage list = wc.goTo("cloud/azure/templates");
            assertThat(list.querySelectorAll(".azure-vm-templates.with-drag-drop .repeated-chunk .dd-handle").size(),
                    is(4));
            // as dragging the last template to the top does
            list.executeJavaScript("const t = document.getElementById('template_advanced-linux');"
                    + "t.parentElement.prepend(t);");
            j.submit(list.getFormByName("config"));
        }
        assertThat(names(cloud), contains("advanced-linux", "basic-windows", "basic-linux", "advanced-windows"));
        // saved
        String saved = Files.readString(j.jenkins.getRootDir().toPath().resolve("config.xml"));
        assertThat(saved.indexOf("<templateName>advanced-linux<"),
                lessThan(saved.indexOf("<templateName>basic-windows<")));

        // a template not in the list sent, such as one added since the page was shown, stays after the others
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            WebRequest request = new WebRequest(new URL(j.getURL(), "cloud/azure/reorderTemplates"),
                    HttpMethod.POST);
            request.setRequestParameters(List.of(new NameValuePair("template", "advanced-windows"),
                    new NameValuePair("template", "basic-linux"), new NameValuePair("template", "advanced-linux")));
            wc.addCrumb(request);
            wc.getPage(request);
        }
        assertThat(names(cloud), contains("advanced-windows", "basic-linux", "advanced-linux", "basic-windows"));
    }

    private static List<String> names(AzureVMCloud cloud) {
        return cloud.getVmTemplates().stream().map(AzureVMAgentTemplate::getTemplateName).toList();
    }

    @Test
    @LocalData
    void failingTemplateCanBeRetried(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template(j, "advanced-windows");
        template.setTemplateStatusDetails("QuotaExceeded");
        template.retrieveTemplateProvisionStrategy().failure();
        assertThat(template.retrieveTemplateProvisionStrategy().isEnabled(), is(false));
        AzureVMCloud cloud = (AzureVMCloud) j.jenkins.getCloud("azure");
        j.jenkins.setLabelString("advanced-windows");
        assertThat(j.jenkins.getLabel("advanced-windows").getClouds(), empty());

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage list = wc.goTo("cloud/azure/templates");
            assertThat(list.asNormalizedText(), containsString("Failing"));
            assertThat(list.asNormalizedText(), containsString("Windows Server 2022"));

            HtmlPage page = wc.goTo("cloud/azure/template/advanced-windows/");
            assertThat(page.asNormalizedText(), containsString("QuotaExceeded"));
            HtmlButton retry = page.querySelector("button[form='azure-vm-retry-provisioning']");
            retry.click();
        }

        assertThat(template.isProvisioningFailing(), is(false));
        assertThat(template.retrieveTemplateProvisionStrategy().isEnabled(), is(true));
        assertThat(j.jenkins.getLabel("advanced-windows").getClouds(), contains(cloud));
    }

    @Test
    @LocalData
    void newTemplateOffersTheBuiltInImages(JenkinsRule j) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage template = create(j, wc, new NameValuePair("name", "brand-new"));

            HtmlSelect builtInImage = template.querySelector(".azure-vm-built-in-image select");
            assertThat(builtInImage.getOptionSize(), is(6));
            assertThat(builtInImage.getSelectedOptions().get(0).getValueAttribute(), is(Constants.UBUNTU_2604_LTS));
        }
    }

    @Test
    @LocalData
    void newTemplateCanBeCreatedDisabled(JenkinsRule j) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlForm template = create(j, wc, new NameValuePair("name", "brand-new")).getFormByName("config");
            HtmlCheckBoxInput enabled = template.getInputByName("templateEnabled");
            assertThat(enabled.isChecked(), is(true));
            enabled.setChecked(false);
            j.submit(template);
        }
        assertThat(template(j, "brand-new").isTemplateDisabled(), is(true));
    }

    @Test
    @LocalData
    void templateCanBeCopied(JenkinsRule j) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            create(j, wc, new NameValuePair("name", "copy"), new NameValuePair("from", "advanced-windows"));
        }
        assertThat(template(j, "copy").getLabels(), is(template(j, "advanced-windows").getLabels()));
        String saved = Files.readString(j.jenkins.getRootDir().toPath().resolve("config.xml"));
        assertThat(saved, containsString("<templateName>copy</templateName>"));
    }

    private static HtmlPage create(JenkinsRule j, JenkinsRule.WebClient wc, NameValuePair... parameters)
            throws Exception {
        WebRequest request = new WebRequest(new URL(j.getURL(), "cloud/azure/create"), HttpMethod.POST);
        request.setRequestParameters(List.of(parameters));
        wc.addCrumb(request);
        HtmlPage page = wc.getPage(request);
        wc.waitForBackgroundJavaScript(5000);
        return page;
    }

    @Test
    @LocalData
    void templatesTabForSystemReaders(JenkinsRule j) throws Exception {
        Jenkins.SYSTEM_READ.setEnabled(true);
        try {
            j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
            j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                    .grant(Jenkins.READ, Jenkins.SYSTEM_READ).everywhere().to("reader"));
            AzureVMCloud cloud = (AzureVMCloud) j.jenkins.clouds.get(0);
            try (ACLContext ignored = ACL.as2(User.getById("reader", true).impersonate2())) {
                assertThat(cloud.getCloudTabs(), hasItem(instanceOf(TemplatesTab.class)));
            }
            try (JenkinsRule.WebClient wc = j.createWebClient().login("reader")) {
                HtmlPage page = wc.goTo("cloud/azure/templates");
                assertThat(page.querySelector(".jenkins-tabs__tab--selected").getTextContent(),
                        containsString(Messages.TemplatesTab_DisplayName()));
            }
        } finally {
            Jenkins.SYSTEM_READ.setEnabled(false);
        }
    }

    @Test
    @LocalData
    void agentServiceCredentialsOnlyForInboundAgents(JenkinsRule j) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo("cloud/azure/template/advanced-windows/");
            HtmlElement os = page.querySelector(".azure-vm-operating-system");
            assertThat(os.getAttribute("class"), not(containsString("azure-vm-operating-system--inbound")));

            HtmlSelect launcher = page.querySelector(".azure-vm-launcher select.dropdownList");
            launcher.setSelectedAttribute(launcher.getOptionByText("Launch agent by connecting it to the controller"), true);
            wc.waitForBackgroundJavaScript(1000);
            assertThat(os.getAttribute("class"), containsString("azure-vm-operating-system--inbound"));

            // built-in images always use SSH
            HtmlPage builtIn = wc.goTo("cloud/azure/template/basic-windows/");
            HtmlElement builtInOs = builtIn.querySelector(".azure-vm-operating-system");
            assertThat(builtInOs.getAttribute("class"), not(containsString("azure-vm-operating-system--inbound")));
        }
    }

    @Test
    @LocalData
    void aRefusedFormKeepsTheTemplate(JenkinsRule j) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            wc.setThrowExceptionOnFailingStatusCode(false);
            HtmlPage page = wc.goTo("cloud/azure/template/advanced-linux/");
            HtmlForm form = page.getFormByName("config");
            form.getInputByName("_.templateName").setValue("advanced-windows");
            HtmlPage result = j.submit(form);
            assertThat(result.getWebResponse().getStatusCode(), is(400));
        }

        assertThat(template(j, "advanced-linux"), notNullValue());
        assertThat(template(j, "advanced-windows"), notNullValue());
    }

    @Test
    @LocalData
    void anInboundWindowsTemplateWithAgentServiceCredentialsAndNoScriptIsRefused(JenkinsRule j) throws Exception {
        for (String id : new String[] {"admin", "domain-join", "agent-service"}) {
            SystemCredentialsProvider.getInstance().getCredentials().add(
                    new UsernamePasswordCredentialsImpl(CredentialsScope.SYSTEM, id, null, "user", "password-123456"));
        }
        template(j, "advanced-windows").setLauncher(new com.microsoft.azure.vmagent.launcher.AzureInboundLauncher());
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            wc.setThrowExceptionOnFailingStatusCode(false);
            HtmlPage page = wc.goTo("cloud/azure/template/advanced-windows/");
            HtmlPage result = j.submit(page.getFormByName("config"));
            assertThat(result.getWebResponse().getStatusCode(), is(400));
        }
    }

    @Test
    @LocalData
    void enableToggleInAppBar(JenkinsRule j) throws Exception {
        submit(j, "advanced-linux");
        assertThat(template(j, "advanced-linux").isTemplateDisabled(), is(false));

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo("cloud/azure/template/advanced-linux/");
            HtmlCheckBoxInput toggle = page.querySelector("#enable-disable-template");
            assertThat(toggle.isChecked(), is(true));
            toggle.setChecked(false);
            j.submit(page.getFormByName("config"));
        }
        assertThat(template(j, "advanced-linux").isTemplateDisabled(), is(true));

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo("cloud/azure/template/advanced-linux/");
            HtmlCheckBoxInput toggle = page.querySelector("#enable-disable-template");
            assertThat(toggle.isChecked(), is(false));
            toggle.setChecked(true);
            j.submit(page.getFormByName("config"));
        }
        assertThat(template(j, "advanced-linux").isTemplateDisabled(), is(false));
    }

    @Test
    void sampleInitScripts(JenkinsRule j) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            String url = "descriptorByName/" + InlineInitScript.class.getName() + "/sampleInitScript?name=";
            assertThat(wc.goTo(url + "windows-ssh", "text/plain").getWebResponse().getContentAsString(),
                    containsString("choco"));
            wc.setThrowExceptionOnFailingStatusCode(false);
            assertThat(wc.goTo(url + "../pom.xml", null).getWebResponse().getStatusCode(), is(404));
        }
    }

    @Test
    void validation(JenkinsRule j) throws Exception {
        WindowsOSConfiguration.DescriptorImpl windows =
                j.jenkins.getDescriptorByType(WindowsOSConfiguration.DescriptorImpl.class);
        DomainJoin.DescriptorImpl domainJoin = j.jenkins.getDescriptorByType(DomainJoin.DescriptorImpl.class);
        assertThat(domainJoin.doCheckDomainName("").kind, is(FormValidation.Kind.ERROR));
        assertThat(domainJoin.doCheckDomainName("example.com").kind, is(FormValidation.Kind.OK));
        assertThat(domainJoin.doCheckCredentialsId("").kind, is(FormValidation.Kind.ERROR));
        assertThat(windows.doCheckAgentServiceCredentialsId("agent-service", "", "").kind,
                is(FormValidation.Kind.ERROR));
        assertThat(windows.doCheckAgentServiceCredentialsId("agent-service", "Start-Agent", null).kind,
                is(FormValidation.Kind.OK));
        assertThat(windows.doCheckAgentServiceCredentialsId("agent-service", null, "https://example.com/a.ps1").kind,
                is(FormValidation.Kind.OK));
        // the field of a source no longer chosen can be sent too
        assertThat(windows.doCheckAgentServiceCredentialsId("agent-service", "", "https://example.com/a.ps1").kind,
                is(FormValidation.Kind.OK));
        // a source another plugin adds, whose fields are its own
        assertThat(windows.doCheckAgentServiceCredentialsId("agent-service", null, null).kind,
                is(FormValidation.Kind.OK));

        InlineInitScript.DescriptorImpl inline = j.jenkins.getDescriptorByType(InlineInitScript.DescriptorImpl.class);
        // for every image, the form hides it for built-in images
        assertThat(inline.doCheckScript("").renderHtml(), containsString("Java"));
        assertThat(inline.doCheckScript("apt-get install -y openjdk-21-jre").renderHtml(),
                not(containsString("Java")));
        UrlInitScript.DescriptorImpl url = j.jenkins.getDescriptorByType(UrlInitScript.DescriptorImpl.class);
        assertThat(url.doCheckUrl("", null).kind, is(FormValidation.Kind.ERROR));
        assertThat(url.doCheckUrl("https://example.com/init.sh", null).kind, is(FormValidation.Kind.OK));
        ExistingStorageAccount.DescriptorImpl storage =
                j.jenkins.getDescriptorByType(ExistingStorageAccount.DescriptorImpl.class);
        assertThat(storage.doCheckUseEntraId(true, false).kind, is(FormValidation.Kind.ERROR));
        assertThat(storage.doCheckUseEntraId(true, true).kind, is(FormValidation.Kind.OK));

        AutoLogon.DescriptorImpl autoLogon = j.jenkins.getDescriptorByType(AutoLogon.DescriptorImpl.class);
        SystemCredentialsProvider.getInstance().getCredentials().add(new BasicSSHUserPrivateKey(
                CredentialsScope.SYSTEM, "ssh-key", "user", null, null, null));
        SystemCredentialsProvider.getInstance().getCredentials().add(new UsernamePasswordCredentialsImpl(
                CredentialsScope.SYSTEM, "password", null, "user", "password-123456"));
        assertThat(autoLogon.doCheckScript("ssh-key").kind, is(FormValidation.Kind.ERROR));
        assertThat(autoLogon.doCheckScript("password").kind, is(FormValidation.Kind.OK));
    }

    @Test
    @LocalData
    void cloudRoundTrip(JenkinsRule j) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo("cloud/azure/configure");
            HtmlSelect resourceGroup = page.querySelector("select.dropdownList");
            assertThat(resourceGroup.getSelectedOptions().get(0).getText(), is("Create new"));
            j.submit(page.getFormByName("config"));
        }

        AzureVMCloud cloud = (AzureVMCloud) j.jenkins.clouds.get(0);
        assertThat(cloud.getResourceGroup(), is(new NewResourceGroup("an-rg")));
        assertThat(cloud.getResourceGroupName(), is("an-rg"));
        assertThat(cloud.getMaxVirtualMachinesLimit(), is(10));
        assertThat(cloud.getVmTemplates().size(), is(4));
        // the generated storage account name is kept
        assertThat(template(j, "basic-linux").getStorageAccountName(), is("storageaccount"));
    }

    @Test
    @LocalData
    void schedulesRoundTrip(JenkinsRule j) throws Exception {
        AgentSchedule workingHours = new AgentSchedule(2, "08:00", "18:00");
        workingHours.setDays("Mon-Fri");
        workingHours.setTimeZone("Europe/London");
        AgentSchedule always = new AgentSchedule(1, null, null);
        for (AzureVMCloudBaseRetentionStrategy strategy : List.of(
                new AzureVMCloudRetensionStrategy(30), new AzureVMCloudOnceRetentionStrategy(),
                new AzureVMCloudPoolRetentionStrategy(24, 1))) {
            strategy.setSchedules(List.of(workingHours, always));
            template(j, "advanced-linux").setRetentionStrategy(strategy);

            submit(j, "advanced-linux");

            assertThat(template(j, "advanced-linux").getRetentionStrategy(), is(strategy));
        }
    }

    @Test
    @LocalData
    void publicIpPrefixRoundTrip(JenkinsRule j) throws Exception {
        String prefix = "/subscriptions/sub/resourceGroups/network-rg/providers/Microsoft.Network/publicIPPrefixes/ci";
        template(j, "advanced-linux").setPublicIPPrefix(prefix);

        submit(j, "advanced-linux");

        assertThat(template(j, "advanced-linux").getPublicIPPrefix(), is(prefix));
        AzureVMAgentTemplate.DescriptorImpl descriptor =
                j.jenkins.getDescriptorByType(AzureVMAgentTemplate.DescriptorImpl.class);
        assertThat(descriptor.doCheckPublicIPPrefix(prefix).kind, is(FormValidation.Kind.OK));
        assertThat(descriptor.doCheckPublicIPPrefix("").kind, is(FormValidation.Kind.OK));
        assertThat(descriptor.doCheckPublicIPPrefix("20.1.2.0/28").kind, is(FormValidation.Kind.ERROR));
    }

    @Test
    @LocalData
    void diskEncryptionSetRoundTrip(JenkinsRule j) throws Exception {
        String set = "/subscriptions/sub/resourceGroups/keys-rg/providers/Microsoft.Compute/diskEncryptionSets/agents";
        template(j, "advanced-linux").setDiskEncryptionSetId(set);

        submit(j, "advanced-linux");

        assertThat(template(j, "advanced-linux").getDiskEncryptionSetId(), is(set));
        AzureVMAgentTemplate.DescriptorImpl descriptor =
                j.jenkins.getDescriptorByType(AzureVMAgentTemplate.DescriptorImpl.class);
        assertThat(descriptor.doCheckDiskEncryptionSetId(set).kind, is(FormValidation.Kind.OK));
        assertThat(descriptor.doCheckDiskEncryptionSetId("my-key").kind, is(FormValidation.Kind.ERROR));
    }

    @Test
    @LocalData
    void initScriptUrlRoundTrip(JenkinsRule j) throws Exception {
        String url = "https://raw.githubusercontent.com/my-org/agent-scripts/main/init.sh";
        UrlInitScript source = new UrlInitScript(url);
        source.setCredentialsId("token");
        template(j, "advanced-linux").setInitScript(source);

        submit(j, "advanced-linux");

        assertThat(template(j, "advanced-linux").getInitScript(), is(source));
        UrlInitScript.DescriptorImpl descriptor = j.jenkins.getDescriptorByType(UrlInitScript.DescriptorImpl.class);
        assertThat(descriptor.doCheckUrl(url, "token").kind, is(FormValidation.Kind.OK));
        assertThat(descriptor.doCheckUrl("http://example.com/init.sh", "token").kind,
                is(FormValidation.Kind.ERROR));
        assertThat(descriptor.doCheckUrl("http://example.com/init.sh", "").kind,
                is(FormValidation.Kind.WARNING));
    }

    @Test
    @LocalData
    void keepFailedDeploymentsRoundTrip(JenkinsRule j) throws Exception {
        template(j, "advanced-linux").setKeepFailedDeployments(true);

        submit(j, "advanced-linux");

        assertThat(template(j, "advanced-linux").isKeepFailedDeployments(), is(true));
    }

    @Test
    @LocalData
    void osDiskRoundTrip(JenkinsRule j) throws Exception {
        // a template without OS disk settings gets a managed disk with the default settings
        submit(j, "advanced-linux");
        assertThat(template(j, "advanced-linux").getOsDisk(), is(new ManagedOSDisk()));

        EphemeralOSDisk ephemeral = new EphemeralOSDisk();
        ephemeral.setPlacement("NvmeDisk");
        ephemeral.setSize(64);
        template(j, "advanced-linux").setOsDisk(ephemeral);
        submit(j, "advanced-linux");
        assertThat(template(j, "advanced-linux").getOsDisk(), is(ephemeral));

        template(j, "advanced-linux").setOsDisk(new EphemeralOSDisk());
        submit(j, "advanced-linux");
        assertThat(template(j, "advanced-linux").getOsDisk(), is(new EphemeralOSDisk()));

        ManagedOSDisk managed = new ManagedOSDisk();
        managed.setStorageAccountType("Premium_LRS");
        managed.setSize(100);
        template(j, "advanced-linux").setOsDisk(managed);
        submit(j, "advanced-linux");
        assertThat(template(j, "advanced-linux").getOsDisk(), is(managed));
        assertThat(template(j, "advanced-linux").getEffectiveOsDiskStorageAccountType(), is("Premium_LRS"));
    }

    @Test
    @LocalData
    void securityTypeRoundTrip(JenkinsRule j) throws Exception {
        submit(j, "advanced-linux");
        assertThat(template(j, "advanced-linux").getSecurityType(), nullValue());

        template(j, "advanced-linux").setSecurityType(new TrustedLaunch());
        submit(j, "advanced-linux");
        assertThat(template(j, "advanced-linux").getSecurityType(), is(new TrustedLaunch()));

        ConfidentialVM confidential = new ConfidentialVM();
        confidential.setSecurityEncryptionType(ConfidentialVM.DISK_WITH_VM_GUEST_STATE);
        template(j, "advanced-linux").setSecurityType(confidential);
        submit(j, "advanced-linux");
        assertThat(template(j, "advanced-linux").getSecurityType(), is(confidential));

        template(j, "advanced-linux").setSecurityType(new ConfidentialVM());
        submit(j, "advanced-linux");
        assertThat(((ConfidentialVM) template(j, "advanced-linux").getSecurityType()).getSecurityEncryptionType(),
                is(ConfidentialVM.VM_GUEST_STATE_ONLY));

        // a standard VM is kept as none
        template(j, "advanced-linux").setSecurityType(new StandardSecurity());
        assertThat(template(j, "advanced-linux").getSecurityType(), nullValue());

        ConfidentialVM.DescriptorImpl descriptor = j.jenkins.getDescriptorByType(ConfidentialVM.DescriptorImpl.class);
        String set = "/subscriptions/sub/resourceGroups/keys-rg/providers/Microsoft.Compute/diskEncryptionSets/agents";
        assertThat(descriptor.doCheckSecurityEncryptionType(ConfidentialVM.VM_GUEST_STATE_ONLY, false, "")
                .kind, is(FormValidation.Kind.OK));
        assertThat(descriptor.doCheckSecurityEncryptionType(ConfidentialVM.VM_GUEST_STATE_ONLY, true, "")
                .kind, is(FormValidation.Kind.ERROR));
        assertThat(descriptor.doCheckSecurityEncryptionType(ConfidentialVM.VM_GUEST_STATE_ONLY, false, set)
                .kind, is(FormValidation.Kind.ERROR));
        assertThat(descriptor.doCheckSecurityEncryptionType(ConfidentialVM.DISK_WITH_VM_GUEST_STATE, false, set)
                .kind, is(FormValidation.Kind.OK));
    }

    /**
     * A template saved before confidential VMs were offered keeps using trusted launch, and saving it again keeps it.
     */
    @Test
    @LocalData
    void trustedLaunchFromBeforeConfidentialVMs(JenkinsRule j) throws Exception {
        assertThat(template(j, "advanced-linux").getSecurityType(), is(new TrustedLaunch()));

        submit(j, "advanced-linux");

        assertThat(template(j, "advanced-linux").getSecurityType(), is(new TrustedLaunch()));
    }

    /**
     * The identity saved as a checkbox and a resource ID is kept, and the storage account's Entra ID setting still
     * checks for it.
     */
    @Test
    @LocalData
    void userAssignedIdentityRoundTrip(JenkinsRule j) throws Exception {
        UserAssignedIdentity identity = new UserAssignedIdentity("/subscriptions/x/uami");
        assertThat(template(j, "basic-windows").getUserAssignedIdentity(), is(identity));
        assertThat(template(j, "basic-windows").isEnableMSI(), is(true));

        submit(j, "basic-windows");
        assertThat(template(j, "basic-windows").getUserAssignedIdentity(), is(identity));
        assertThat(template(j, "basic-windows").isEnableMSI(), is(true));

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo("cloud/azure/template/basic-windows/");
            HtmlCheckBoxInput enabled = page.querySelector("input[type=checkbox][name='_.userAssignedIdentity']");
            assertThat(enabled.isChecked(), is(true));
            HtmlElement entraId = page.querySelector("[checkUrl*='checkUseEntraId']");
            assertThat(entraId.getAttribute("checkDependsOn"), containsString("userAssignedIdentity"));
        }

        template(j, "basic-windows").setUserAssignedIdentity(null);
        submit(j, "basic-windows");
        assertThat(template(j, "basic-windows").getUserAssignedIdentity(), nullValue());
    }

    @Test
    @LocalData
    void scaleSetRoundTrip(JenkinsRule j) throws Exception {
        submit(j, "advanced-linux");
        assertThat(template(j, "advanced-linux").getScaleSet(), nullValue());

        UniformScaleSet scaleSet = new UniformScaleSet("agents-vmss");
        scaleSet.setResourceGroup("vmss-rg");
        scaleSet.setExecuteInitScriptAsRoot(false);
        template(j, "advanced-linux").setScaleSet(scaleSet);
        submit(j, "advanced-linux");
        AzureVMAgentTemplate after = template(j, "advanced-linux");
        assertThat(after.getScaleSet(), is(scaleSet));
        assertThat(after.getScaleSet().isExecuteInitScriptAsRoot(), is(false));
        assertThat(after.getLauncher(), instanceOf(AzureInboundLauncher.class));
    }

    @Test
    @LocalData
    void scaleSetHidesTheVirtualMachineSettingsButNotTheLaunchMethod(JenkinsRule j) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo("cloud/azure/template/basic-linux/");
            HtmlElement launcher = page.querySelector(".azure-vm-launcher");
            HtmlElement virtualMachine = page.querySelector("div.azure-vm-not-for-scale-set");
            // built-in images are launched over SSH
            assertThat(launcher.hasAttribute("hidden"), is(true));
            assertThat(virtualMachine.hasAttribute("hidden"), is(false));

            HtmlCheckBoxInput useScaleSet = page.querySelector(".azure-vm-scale-set input.optional-block-control");
            useScaleSet.click();
            wc.waitForBackgroundJavaScript(1000);
            assertThat(virtualMachine.hasAttribute("hidden"), is(true));
            assertThat(launcher.hasAttribute("hidden"), is(false));
            // nor does the built-in image chosen for virtual machines: the scale set's image may be any system's,
            // and need an init script
            HtmlSelect os = page.querySelector(".azure-vm-operating-system select.dropdownList");
            assertThat(os.isDisabled(), is(false));
            assertThat(page.getFormByName("config").getAttribute("class"),
                    not(containsString("azure-vm-template--built-in")));

            HtmlForm form = page.getFormByName("config");
            form.getInputByName("_.name").setValue("agents-vmss");
            HtmlSelect launchMethod = page.querySelector(".azure-vm-launcher select.dropdownList");
            launchMethod.setSelectedAttribute(
                    launchMethod.getOptionByText("Launch agent by connecting it to the controller"), true);
            j.submit(form);
        }

        // the built-in image, which is not used, does not make the agents of the scale set use SSH
        AzureVMAgentTemplate after = template(j, "basic-linux");
        assertThat(after.getScaleSet(), is(new UniformScaleSet("agents-vmss")));
        assertThat(after.getLauncher(), instanceOf(AzureInboundLauncher.class));
    }

    @Test
    @LocalData
    void timeZoneOfAScheduleIsSuggestedAsTheUserTypes(JenkinsRule j) throws Exception {
        AgentSchedule workingHours = new AgentSchedule(2, "08:00", "18:00");
        workingHours.setTimeZone("Europe/London");
        AzureVMCloudRetensionStrategy strategy = new AzureVMCloudRetensionStrategy(30);
        strategy.setSchedules(List.of(workingHours));
        template(j, "advanced-linux").setRetentionStrategy(strategy);

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo("cloud/azure/template/advanced-linux/");
            HtmlInput timeZone = page.querySelector("input.auto-complete[name='_.timeZone']");
            assertThat(timeZone.getValue(), is("Europe/London"));
        }
        AgentSchedule.DescriptorImpl descriptor = j.jenkins.getDescriptorByType(AgentSchedule.DescriptorImpl.class);
        assertThat(descriptor.doAutoCompleteTimeZone("london").getValues(), contains("Europe/London"));
        assertThat(descriptor.doAutoCompleteTimeZone("new york").getValues(), contains("America/New_York"));
        List<String> europe = descriptor.doAutoCompleteTimeZone("EUROPE/").getValues();
        assertThat(europe, hasItems("Europe/London", "Europe/Paris"));
        assertThat(europe.get(0), is("Europe/Amsterdam"));
        assertThat(descriptor.doAutoCompleteTimeZone("utc").getValues().get(0), is("UTC"));
        assertThat(descriptor.doAutoCompleteTimeZone("").getValues(), empty());
    }

    @Test
    @LocalData
    void copyingAFailingTemplateUpdatesTheCloudsOfItsLabels(JenkinsRule j) throws Exception {
        template(j, "advanced-windows").retrieveTemplateProvisionStrategy().failure();
        j.jenkins.setLabelString("advanced-windows");
        AzureVMCloud cloud = (AzureVMCloud) j.jenkins.getCloud("azure");
        assertThat(j.jenkins.getLabel("advanced-windows").getClouds(), empty());

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            create(j, wc, new NameValuePair("name", "copy"), new NameValuePair("from", "advanced-windows"));
        }

        assertThat(j.jenkins.getLabel("advanced-windows").getClouds(), contains(cloud));
    }

    @Test
    @LocalData
    void savingATemplateUpdatesTheCloudsOfItsLabels(JenkinsRule j) throws Exception {
        j.jenkins.setLabelString("relabelled");
        AzureVMCloud cloud = (AzureVMCloud) j.jenkins.getCloud("azure");
        assertThat(j.jenkins.getLabel("advanced-linux").getClouds(), contains(cloud));
        assertThat(j.jenkins.getLabel("relabelled").getClouds(), empty());

        submit(j, "advanced-linux", form -> form.getInputByName("_.labels").setValue("relabelled"));

        assertThat(j.jenkins.getLabel("relabelled").getClouds(), contains(cloud));
        assertThat(j.jenkins.getLabel("advanced-linux").getClouds(), empty());
    }

    @Test
    @LocalData
    void deletingATemplateUpdatesTheCloudsOfItsLabels(JenkinsRule j) throws Exception {
        AzureVMCloud cloud = (AzureVMCloud) j.jenkins.getCloud("azure");
        assertThat(j.jenkins.getLabel("advanced-linux").getClouds(), contains(cloud));

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            WebRequest request = new WebRequest(
                    new URL(j.getURL(), "cloud/azure/template/advanced-linux/doDelete"), HttpMethod.POST);
            wc.addCrumb(request);
            wc.getPage(request);
        }

        assertThat(j.jenkins.getLabel("advanced-linux").getClouds(), empty());
    }

    @Test
    @LocalData
    void creatingATemplateUpdatesTheCloudsOfItsLabels(JenkinsRule j) throws Exception {
        j.jenkins.setLabelString("brand-new");
        AzureVMCloud cloud = (AzureVMCloud) j.jenkins.getCloud("azure");
        assertThat(j.jenkins.getLabel("brand-new").getClouds(), empty());

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlForm template = create(j, wc, new NameValuePair("name", "brand-new")).getFormByName("config");
            template.getInputByName("_.labels").setValue("brand-new");
            j.submit(template);
        }

        assertThat(j.jenkins.getLabel("brand-new").getClouds(), contains(cloud));
    }

    private static void submit(JenkinsRule j, String templateName) throws Exception {
        submit(j, templateName, form -> { });
    }

    private static void submit(JenkinsRule j, String templateName, Consumer<HtmlForm> edit) throws Exception {
        for (String id : new String[] {"admin", "domain-join", "agent-service"}) {
            SystemCredentialsProvider.getInstance().getCredentials().add(
                    new UsernamePasswordCredentialsImpl(CredentialsScope.SYSTEM, id, null, "user", "password-123456"));
        }
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlForm form = wc.goTo("cloud/azure/template/" + templateName + "/").getFormByName("config");
            edit.accept(form);
            j.submit(form);
        }
    }

    private static AzureVMAgentTemplate template(JenkinsRule j, String name) {
        return ((AzureVMCloud) j.jenkins.clouds.get(0)).getTemplate(name);
    }
}
