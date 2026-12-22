package com.microsoft.azure.vmagent.util;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate.ImageReferenceTypeClass;
import hudson.model.Node;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class TemplateUtilTest {

    private static AzureVMAgentTemplate template(String topLevelType, ImageReferenceTypeClass image, String subnet) {
        return new AzureVMAgentTemplate("pool", null, "linux", "UK South", null, "Standard_D2s_v5", null,
                "Standard_LRS", null, null, "managed", "1", Node.Mode.NORMAL, topLevelType, image, null, null, null,
                "creds", "vnet", "rg", subnet, null, "/home/jenkins", null, null, false);
    }

    private static ImageReferenceTypeClass marketplace(String publisher, String galleryName) {
        return new ImageReferenceTypeClass(null, null, publisher, "offer", "sku", "latest", galleryName, null, null,
                null, null);
    }

    private static ImageReferenceTypeClass gallery(String name, String publisher) {
        return new ImageReferenceTypeClass(null, null, publisher, null, null, null, name, "definition", "1.0.0",
                "subscription", "rg");
    }

    @Test
    void emptyAndMissingValuesAreTheSame(@SuppressWarnings("unused") JenkinsRule j) {
        assertThat(TemplateUtil.checkSame(
                template(Constants.IMAGE_TOP_LEVEL_ADVANCED, gallery("images", null), ""),
                template(Constants.IMAGE_TOP_LEVEL_ADVANCED, gallery("images", null), null)), is(true));
    }

    @Test
    void onlyTheSettingsOfTheImageInUseAreCompared(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate stored = template(Constants.IMAGE_TOP_LEVEL_ADVANCED, gallery("images", "old"), null);
        stored.setBuiltInImage(Constants.WINDOWS_SERVER_2022);
        AzureVMAgentTemplate saved = template(Constants.IMAGE_TOP_LEVEL_ADVANCED, gallery("images", null), null);
        saved.setBuiltInImage(Constants.UBUNTU_2404_LTS);

        assertThat(TemplateUtil.checkSame(stored, saved), is(true));
    }

    @Test
    void aDifferentImageIsNotTheSame(@SuppressWarnings("unused") JenkinsRule j) {
        assertThat(TemplateUtil.checkSame(
                template(Constants.IMAGE_TOP_LEVEL_ADVANCED, gallery("images", null), null),
                template(Constants.IMAGE_TOP_LEVEL_ADVANCED, gallery("other", null), null)), is(false));
        assertThat(TemplateUtil.checkSame(
                template(Constants.IMAGE_TOP_LEVEL_ADVANCED, marketplace("canonical", null), null),
                template(Constants.IMAGE_TOP_LEVEL_ADVANCED, gallery("images", "canonical"), null)), is(false));
        AzureVMAgentTemplate ubuntu = template(Constants.IMAGE_TOP_LEVEL_BASIC, null, null);
        ubuntu.setBuiltInImage(Constants.UBUNTU_2404_LTS);
        AzureVMAgentTemplate windows = template(Constants.IMAGE_TOP_LEVEL_BASIC, null, null);
        windows.setBuiltInImage(Constants.WINDOWS_SERVER_2022);
        assertThat(TemplateUtil.checkSame(ubuntu, windows), is(false));
    }
}
