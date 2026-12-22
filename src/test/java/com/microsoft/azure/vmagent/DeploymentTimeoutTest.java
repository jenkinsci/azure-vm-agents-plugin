package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import com.microsoft.azure.vmagent.resources.ExistingResourceGroup;
import hudson.util.FormValidation;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * Verification rejects a deployment timeout under 1200 seconds, after which the cloud never provisions, so a
 * shorter one must not be accepted silently.
 */
@WithJenkins
class DeploymentTimeoutTest {

    private static AzureVMCloud cloud() {
        return new AzureVMCloud("azure", "credentials", new ExistingResourceGroup("agents"));
    }

    @Test
    void formShowsAnErrorForATimeoutUnderTheMinimum(JenkinsRule j) {
        AzureVMCloud.DescriptorImpl descriptor = j.jenkins.getDescriptorByType(AzureVMCloud.DescriptorImpl.class);

        assertThat(descriptor.doCheckDeploymentTimeout("600").kind, is(FormValidation.Kind.ERROR));
        assertThat(descriptor.doCheckDeploymentTimeout("ten").kind, is(FormValidation.Kind.ERROR));
        assertThat(descriptor.doCheckDeploymentTimeout("2147483648").kind, is(FormValidation.Kind.ERROR));
        assertThat(descriptor.doCheckDeploymentTimeout("1200").kind, is(FormValidation.Kind.OK));
        assertThat(descriptor.doCheckDeploymentTimeout("").kind, is(FormValidation.Kind.OK));
    }

    @Test
    void timeoutUnderTheMinimumIsRaisedToIt(JenkinsRule j) {
        AzureVMCloud cloud = cloud();

        cloud.setDeploymentTimeout(600);
        assertThat(cloud.getDeploymentTimeout(), is(1200));
        cloud.setDeploymentTimeout(1800);
        assertThat(cloud.getDeploymentTimeout(), is(1800));
    }

    @Test
    void savedTimeoutUnderTheMinimumIsRaisedToIt(JenkinsRule j) {
        String saved = Jenkins.XSTREAM2.toXML(cloud()).replace("<deploymentTimeout>1200</deploymentTimeout>",
                "<deploymentTimeout>600</deploymentTimeout>");

        AzureVMCloud loaded = (AzureVMCloud) Jenkins.XSTREAM2.fromXML(saved);

        assertThat(loaded.getDeploymentTimeout(), is(1200));
    }
}
