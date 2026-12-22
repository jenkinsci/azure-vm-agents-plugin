package com.microsoft.azure.vmagent.util;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.image.AzureImage;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.image.GalleryImage;
import com.microsoft.azure.vmagent.image.MarketplaceImage;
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
    void onlyTheSettingsOfTheImageInUseAreCompared(@SuppressWarnings("unused") JenkinsRule j) {
        // an agent keeps the template it was created with, which may still have the built-in image it once used
        AzureVMAgentTemplate stored = template(new GalleryImage("rg", "images", "definition"));
        stored.setBuiltInImage(Constants.WINDOWS_SERVER_2022);
        AzureVMAgentTemplate saved = template(new GalleryImage("rg", "images", "definition"));

        assertThat(TemplateUtil.checkSame(stored, saved), is(true));
    }

    @Test
    void aDifferentPublicIpPrefixIsNotTheSame(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate stored = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        AzureVMAgentTemplate saved = template(new BuiltInImage(Constants.UBUNTU_2404_LTS));
        saved.setPublicIPPrefix("/subscriptions/sub/resourceGroups/rg/providers/Microsoft.Network/publicIPPrefixes/ci");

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
}
