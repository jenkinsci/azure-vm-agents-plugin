package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.models.OrchestrationMode;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSet;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import com.microsoft.azure.vmagent.initscript.UrlInitScript;
import com.microsoft.azure.vmagent.launcher.AzureInboundLauncher;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.resources.ExistingResourceGroup;
import com.microsoft.azure.vmagent.scaleset.UniformScaleSet;
import hudson.util.FormValidation;
import java.util.List;
import jenkins.model.JenkinsLocationConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * Verifying a template whose agents come from a scale set, against a mocked Azure.
 */
@WithJenkins
class ScaleSetVerificationTest {

    private AzureResourceManager azure;
    private VirtualMachineScaleSet scaleSet;
    private AzureVMCloud cloud;
    private AzureVMAgentTemplate template;
    private AzureVMManagementServiceDelegate delegate;

    @BeforeEach
    void setUp(JenkinsRule j) throws Exception {
        azure = mock(AzureResourceManager.class, RETURNS_DEEP_STUBS);
        scaleSet = mock(VirtualMachineScaleSet.class, RETURNS_DEEP_STUBS);
        when(scaleSet.orchestrationMode()).thenReturn(OrchestrationMode.UNIFORM);
        when(scaleSet.overProvisionEnabled()).thenReturn(false);
        when(azure.virtualMachineScaleSets().getByResourceGroup("agents-rg", "agents")).thenReturn(scaleSet);
        delegate = AzureVMManagementServiceDelegate.getInstance(azure, "azure-cred");
        cloud = spy(new AzureVMCloud("azure", "azure-cred", new ExistingResourceGroup("agents-rg")));
        doReturn(delegate).when(cloud).getServiceDelegate();
        // only what agents need: no region, size or image, which the scale set has
        template = new AzureVMAgentTemplate("vmss", null, null, "admin", null);
        // in the resource group of the cloud
        template.setScaleSet(new UniformScaleSet("agents"));
        template.setLauncher(new AzureSSHLauncher());
        cloud.setVmTemplates(List.of(template));
        SystemCredentialsProvider.getInstance().getCredentials().add(
                new UsernamePasswordCredentialsImpl(CredentialsScope.SYSTEM, "admin", null, "azureuser", "Passw0rd!123"));
    }

    @Test
    void aTemplateWithAUniformScaleSetIsValid() throws Exception {
        assertThat(template.verifyTemplate(), empty());
        // the virtual machine settings, such as the image, are not verified
        verify(azure, never()).virtualMachineImages();
    }

    @Test
    void theScaleSetIsVerified() throws Exception {
        when(scaleSet.orchestrationMode()).thenReturn(OrchestrationMode.FLEXIBLE);

        assertThat(template.verifyTemplate(),
                contains(Messages.UniformScaleSet_Not_Uniform("agents", OrchestrationMode.FLEXIBLE)));
    }

    @Test
    void sshAgentsNeedTheirCredentials() throws Exception {
        template = new AzureVMAgentTemplate("vmss", null, null, "missing", null);
        template.setScaleSet(new UniformScaleSet("agents"));
        cloud.setVmTemplates(List.of(template));

        assertThat(template.verifyTemplate(), contains("Could not find credentials with id: missing"));
    }

    @Test
    void inboundAgentsNeedAnInitScriptAndTheJenkinsUrl() throws Exception {
        template.setLauncher(new AzureInboundLauncher());
        JenkinsLocationConfiguration.get().setUrl(null);

        assertThat(template.verifyTemplate(), contains(Messages.UniformScaleSet_Inbound_Needs_Init_Script(),
                Messages.UniformScaleSet_Inbound_Needs_Jenkins_Url()));

        template.setInitScriptSource(new UrlInitScript("https://example.com/init.sh"));
        JenkinsLocationConfiguration.get().setUrl("https://jenkins.example.com/");
        assertThat(template.verifyTemplate(), empty());
    }

    @Test
    void theVerifyButtonWarnsThatIdleAgentsAreDeletedRatherThanStopped() {
        assertThat(ScaleSetAgents.verifyForm(template, delegate, "agents-rg").kind, is(FormValidation.Kind.OK));

        template.setShutdownOnIdle(true);
        FormValidation result = ScaleSetAgents.verifyForm(template, delegate, "agents-rg");
        assertThat(result.kind, is(FormValidation.Kind.WARNING));
        assertThat(result.getMessage(), containsString("idle agents are deleted instead"));

        when(scaleSet.overProvisionEnabled()).thenReturn(true);
        result = ScaleSetAgents.verifyForm(template, delegate, "agents-rg");
        assertThat(result.kind, is(FormValidation.Kind.ERROR));
        assertThat(result.getMessage(), containsString("overprovisions"));
    }
}
