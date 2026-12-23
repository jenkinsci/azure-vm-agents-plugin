package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.util.Constants;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * Docker is installed by a script on Ubuntu; ticking it never swaps the marketplace image.
 */
@WithJenkins
class BuiltInImageDockerTest {

    private static String imageSku(String name, boolean docker) {
        BuiltInImage image = new BuiltInImage(name);
        image.setInstallDocker(docker);
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("agents", "UK South", "Standard_D2s_v5", "admin",
                image);
        return (String) AzureVMAgentTemplate.getTemplateProperties(template).get("imageSku");
    }

    @Test
    void windowsWithDockerUsesTheImageThatIsStillPublished(JenkinsRule j) {
        // 2019-Datacenter-with-Containers has no image versions left
        assertThat(imageSku(Constants.WINDOWS_SERVER_2019, true), is("2019-Datacenter"));
        assertThat(imageSku(Constants.WINDOWS_SERVER_2022, true), is(imageSku(Constants.WINDOWS_SERVER_2022, false)));
    }

    @Test
    void ubuntuWithDockerUsesTheSameImage(JenkinsRule j) {
        assertThat(imageSku(Constants.UBUNTU_2404_LTS, true), is("server"));
    }
}
