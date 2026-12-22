package com.microsoft.azure.vmagent.test.jcasc;

import static io.jenkins.plugins.casc.misc.Util.getJenkinsRoot;
import static io.jenkins.plugins.casc.misc.Util.toYamlString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.core.Is.is;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.AzureVMCloud;
import com.microsoft.azure.vmagent.launcher.AzureInboundLauncher;
import com.microsoft.azure.vmagent.scaleset.UniformScaleSet;
import io.jenkins.plugins.casc.ConfigurationContext;
import io.jenkins.plugins.casc.ConfiguratorRegistry;
import io.jenkins.plugins.casc.misc.ConfiguredWithCode;
import io.jenkins.plugins.casc.misc.JenkinsConfiguredWithCodeRule;
import io.jenkins.plugins.casc.misc.junit.jupiter.WithJenkinsConfiguredWithCode;
import io.jenkins.plugins.casc.model.CNode;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

/**
 * A template whose agents come from an existing Uniform scale set.
 */
@WithJenkinsConfiguredWithCode
class ScaleSetConfigAsCodeTest {

    @Test
    @ConfiguredWithCode("scaleSet.yaml")
    void importConfiguresTheScaleSet(JenkinsConfiguredWithCodeRule r) {
        AzureVMCloud cloud = (AzureVMCloud) r.jenkins.clouds.get(0);
        AzureVMAgentTemplate template = cloud.getVmTemplates().get(0);
        UniformScaleSet expected = new UniformScaleSet("agents-vmss");
        expected.setResourceGroup("vmss-rg");
        assertThat(template.getScaleSet(), is(expected));
        assertThat(template.getScaleSet().resolveResourceGroup("jenkins"), is("vmss-rg"));
        // the default built-in image is not used, so it does not decide the launch method
        assertThat(template.getLauncher(), instanceOf(AzureInboundLauncher.class));
    }

    @Test
    @ConfiguredWithCode("scaleSet.yaml")
    void exportIncludesTheScaleSet(JenkinsConfiguredWithCodeRule r) throws Exception {
        ConfigurationContext context = new ConfigurationContext(ConfiguratorRegistry.get());
        CNode clouds = getJenkinsRoot(context).get("clouds");

        String expected = Files.readString(Paths.get(getClass().getResource("expectedScaleSet.yaml").toURI()));
        assertThat(toYamlString(clouds), is(expected));
    }
}
