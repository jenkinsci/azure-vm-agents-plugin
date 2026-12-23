package com.microsoft.azure.vmagent.util;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.security.ConfidentialVM;
import com.microsoft.azure.vmagent.security.TrustedLaunch;
import com.microsoft.azure.vmagent.DataDisk;
import com.microsoft.azure.vmagent.disktype.UltraDisk;
import com.microsoft.azure.vmagent.image.AzureImage;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.image.GalleryImage;
import com.microsoft.azure.vmagent.image.MarketplaceImage;
import com.microsoft.azure.vmagent.initscript.InlineInitScript;
import com.microsoft.azure.vmagent.initscript.UrlInitScript;
import com.microsoft.azure.vmagent.osdisk.EphemeralOSDisk;
import com.microsoft.azure.vmagent.osdisk.ManagedOSDisk;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class TemplateUtilTest {

    private static AzureVMAgentTemplate template(AzureImage image) {
        return new AzureVMAgentTemplate("pool", "UK South", "Standard_D2s_v5", "creds", image);
    }

    @Test
    void emptyAndMissingValuesAreTheSame(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate empty = template(new GalleryImage("rg", "images", "definition"));
        empty.setSubnetName("");
        AzureVMAgentTemplate missing = template(new GalleryImage("rg", "images", "definition"));
        missing.setSubnetName(null);

        assertThat(TemplateUtil.checkSame(empty, missing), is(true));
    }

    @Test
    void aDifferentPublicIpPrefixIsNotTheSame(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate stored = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        AzureVMAgentTemplate saved = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        saved.setPublicIPPrefix("/subscriptions/sub/resourceGroups/rg/providers/Microsoft.Network/publicIPPrefixes/ci");

        assertThat(TemplateUtil.checkSame(stored, saved), is(false));
    }

    @Test
    void differentDataDisksAreNotTheSame(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate stored = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        stored.setDataDisks(List.of(ultraDisk(5000)));
        AzureVMAgentTemplate saved = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        saved.setDataDisks(List.of(ultraDisk(5000)));
        assertThat(TemplateUtil.checkSame(stored, saved), is(true));

        saved.setDataDisks(List.of(ultraDisk(8000)));
        assertThat(TemplateUtil.checkSame(stored, saved), is(false));
        saved.setDataDisks(List.of());
        assertThat(TemplateUtil.checkSame(stored, saved), is(false));
        stored.setDataDisks(null);
        assertThat(TemplateUtil.checkSame(stored, saved), is(true));
    }

    @Test
    void aStoppedVMCantBeStartedAgainForATemplateWithOtherDataDisks(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate deployedWith = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        deployedWith.setDataDisks(List.of(ultraDisk(5000)));
        AzureVMAgentTemplate template = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        template.setDataDisks(List.of(ultraDisk(5000)));
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(true));

        // starting it again wouldn't change the performance of its disks
        template.setDataDisks(List.of(ultraDisk(8000)));
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(false));
        template.setDataDisks(null);
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(false));
        deployedWith.setDataDisks(List.of());
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(true));
    }

    @Test
    void aStoppedVMCantBeStartedAgainForATemplateWithAnotherOSDisk(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate deployedWith = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        AzureVMAgentTemplate template = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        // a managed disk with the default settings is the same as none
        template.setOsDisk(new ManagedOSDisk());
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(true));

        // starting it again wouldn't change its disk
        ManagedOSDisk premium = new ManagedOSDisk();
        premium.setStorageAccountType("Premium_LRS");
        template.setOsDisk(premium);
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(false));
        template.setOsDisk(new EphemeralOSDisk());
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(false));
        deployedWith.setOsDisk(new EphemeralOSDisk());
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(true));

        // nor the type it has from the storage account
        deployedWith.setOsDisk(new ManagedOSDisk());
        template.setOsDisk(new ManagedOSDisk());
        template.setStorageAccountType("Premium_LRS");
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(false));
        deployedWith.setStorageAccountType("Premium_LRS");
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(true));
    }

    @Test
    void aStoppedVMCantBeStartedAgainForATemplateThatEncryptsAtHostNow(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate deployedWith = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        AzureVMAgentTemplate template = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(true));

        template.setEncryptionAtHost(true);
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(false));
        deployedWith.setEncryptionAtHost(true);
        assertThat(TemplateUtil.canStartAgainFor(deployedWith, template), is(true));
    }

    private static DataDisk ultraDisk(int iops) {
        DataDisk disk = new DataDisk(64);
        UltraDisk type = new UltraDisk();
        type.setIops(iops);
        disk.setDiskType(type);
        return disk;
    }

    @Test
    void enablingBootDiagnosticsIsNotTheSame(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate stored = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        AzureVMAgentTemplate saved = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        saved.setBootDiagnostics(true);

        assertThat(TemplateUtil.checkSame(stored, saved), is(false));
    }

    @Test
    void aDifferentImageIsNotTheSame(@SuppressWarnings("unused") JenkinsRule j) {
        assertThat(TemplateUtil.checkSame(template(new GalleryImage("rg", "images", "definition")),
                template(new GalleryImage("rg", "other", "definition"))), is(false));
        assertThat(TemplateUtil.checkSame(template(new MarketplaceImage("canonical", "offer", "sku")),
                template(new GalleryImage("rg", "images", "definition"))), is(false));
        assertThat(TemplateUtil.checkSame(template(new BuiltInImage(Constants.UBUNTU_2404_LTS)),
                template(new BuiltInImage(Constants.WINDOWS_SERVER_2022))), is(false));
    }

    @Test
    void diskEncryptionSetsAreTheSameWhateverTheCaseOfTheirIds(@SuppressWarnings("unused") JenkinsRule j) {
        String id = "/subscriptions/sub/resourceGroups/keys-rg/providers/Microsoft.Compute/diskEncryptionSets/agents";
        AzureVMAgentTemplate stored = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        stored.setDiskEncryptionSetId(id);
        AzureVMAgentTemplate saved = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        saved.setDiskEncryptionSetId(id.toLowerCase(java.util.Locale.ROOT));

        assertThat(TemplateUtil.checkSame(stored, saved), is(true));
        saved.setDiskEncryptionSetId(id.replace("agents", "other"));
        assertThat(TemplateUtil.checkSame(stored, saved), is(false));
    }

    @Test
    void initScriptsAreTheSameWhateverTheWhitespaceAroundThem(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate stored = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        stored.setInitScript(new InlineInitScript("echo hi"));
        AzureVMAgentTemplate saved = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        saved.setInitScript(new InlineInitScript("echo hi\n"));

        assertThat(TemplateUtil.checkSame(stored, saved), is(true));
        saved.setInitScript(new UrlInitScript("https://example.com/init.sh"));
        assertThat(TemplateUtil.checkSame(stored, saved), is(false));
        // an empty inline script is no script
        stored.setInitScript(new InlineInitScript(" "));
        saved.setInitScript(null);
        assertThat(TemplateUtil.checkSame(stored, saved), is(true));
    }

    @Test
    void aStoppedVMIsNotStartedAgainForAScaleSetTemplate(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate standalone = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        AzureVMAgentTemplate scaleSet = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        scaleSet.setScaleSet(new com.microsoft.azure.vmagent.scaleset.UniformScaleSet("agents"));

        assertThat(TemplateUtil.canStartAgainFor(standalone, scaleSet), is(false));
        assertThat(TemplateUtil.canStartAgainFor(null, scaleSet), is(false));
        assertThat(TemplateUtil.canStartAgainFor(standalone, standalone), is(true));
    }

    @Test
    void aScaleSetWhoseInitScriptRunsAsAnotherUserIsNotTheSame(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate stored = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        stored.setScaleSet(new com.microsoft.azure.vmagent.scaleset.UniformScaleSet("agents"));
        AzureVMAgentTemplate saved = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        saved.setScaleSet(new com.microsoft.azure.vmagent.scaleset.UniformScaleSet("agents"));
        assertThat(TemplateUtil.checkSame(stored, saved), is(true));

        saved.getScaleSet().setExecuteInitScriptAsRoot(false);
        assertThat(TemplateUtil.checkSame(stored, saved), is(false));
    }

    @Test
    void aConfidentialVMIsNotTheSameAsAnotherVM(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate stored = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        AzureVMAgentTemplate saved = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        saved.setSecurityType(new ConfidentialVM());
        assertThat(TemplateUtil.checkSame(stored, saved), is(false));

        stored.setSecurityType(new ConfidentialVM());
        assertThat(TemplateUtil.checkSame(stored, saved), is(true));
        ((ConfidentialVM) saved.getSecurityType()).setSecurityEncryptionType(ConfidentialVM.DISK_WITH_VM_GUEST_STATE);
        assertThat(TemplateUtil.checkSame(stored, saved), is(false));
    }

    @Test
    void aTrustedLaunchVMIsNotAStandardVM(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate standard = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        AzureVMAgentTemplate trusted = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        trusted.setSecurityType(new TrustedLaunch());
        AzureVMAgentTemplate alsoTrusted = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        alsoTrusted.setSecurityType(new TrustedLaunch());

        assertThat(TemplateUtil.checkSame(standard, trusted), is(false));
        assertThat(TemplateUtil.checkSame(trusted, standard), is(false));
        assertThat(TemplateUtil.checkSame(trusted, alsoTrusted), is(true));

        // a stopped VM isn't started again for a template with another security type
        assertThat(TemplateUtil.canStartAgainFor(standard, trusted), is(false));
        assertThat(TemplateUtil.canStartAgainFor(trusted, standard), is(false));
        assertThat(TemplateUtil.canStartAgainFor(trusted, alsoTrusted), is(true));
        // a VM whose template isn't known was a standard VM
        assertThat(TemplateUtil.canStartAgainFor(null, trusted), is(false));
        assertThat(TemplateUtil.canStartAgainFor(null, standard), is(true));
    }
}
