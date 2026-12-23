package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.Mockito.mock;

import com.azure.resourcemanager.AzureResourceManager;
import com.microsoft.azure.vmagent.image.AzureImage;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.image.ManagedImage;
import com.microsoft.azure.vmagent.image.MarketplaceImage;
import com.microsoft.azure.vmagent.util.Constants;
import hudson.util.Secret;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Checks of agent templates that don't need Azure.
 */
class TemplateVerifierTest {

    private static final String OK = Constants.OP_SUCCESS;

    private final TemplateVerifier verifier = new TemplateVerifier(mock(AzureResourceManager.class), "azure-cred");

    @Test
    void templateNamesMustNotUseReservedWords() {
        assertThat(verifier.verifyTemplateName("linux-agent"), equalTo(OK));
        for (String name : List.of("login-agent", "Microsoft-agent", "windows", "xbox1")) {
            assertThat(name, verifier.verifyTemplateName(name), equalTo(Messages.Azure_GC_Template_Name_Reserved()));
        }
    }

    @Test
    void executorsMustBeAPositiveNumber() {
        assertThat(TemplateVerifier.verifyNoOfExecutors("2"), equalTo(OK));
        assertThat(TemplateVerifier.verifyNoOfExecutors(""),
                equalTo(Messages.Azure_GC_Template_Executors_Null_Or_Empty()));
        assertThat(TemplateVerifier.verifyNoOfExecutors("0"),
                equalTo(Messages.Azure_GC_Template_Executors_Not_Positive()));
        assertThat(TemplateVerifier.verifyNoOfExecutors("two"),
                equalTo(Messages.Azure_GC_Template_Executors_Not_Positive()));
    }

    @Test
    void templatesNeedARetentionStrategy() {
        assertThat(TemplateVerifier.verifyRetentionTime(null), equalTo(Messages.Azure_GC_Template_RT_Null_Or_Empty()));
        assertThat(TemplateVerifier.verifyRetentionTime(new AzureVMCloudRetensionStrategy(60)), equalTo(OK));
    }

    @Test
    void cloudsNeedAValidTimeoutAndNewResourceGroupName() {
        assertThat(verifier.verifyConfiguration("agents", false, "1200"), equalTo(OK));
        assertThat(verifier.verifyConfiguration("agents", false, "-1"), startsWith("Invalid Timeout"));
        assertThat(verifier.verifyConfiguration("bad name!", false, "1200"),
                equalTo("Error: " + Messages.Azure_GC_Template_ResourceGroupName_Err()));
        // an existing resource group was named in Azure already
        assertThat(verifier.verifyConfiguration("bad name!", true, "1200"), equalTo(OK));
    }

    @Test
    void imagesMustBeOfAKindTheDeploymentKnows() {
        assertThat(TemplateVerifier.verifyImageParameters(new BuiltInImage(null)), equalTo(OK));
        assertThat(TemplateVerifier.verifyImageParameters(new BuiltInImage("Debian 3")),
                equalTo(Messages.Azure_GC_Template_BuiltIn_Not_Valid()));
        assertThat(TemplateVerifier.verifyImageParameters(new ManagedImage("/images/x")), equalTo(OK));
        assertThat(TemplateVerifier.verifyImageParameters(new MarketplaceImage("p", null, "s")),
                startsWith("Failed to validate the provided image reference"));
        assertThat(TemplateVerifier.verifyImageParameters(new AzureImage() {
        }), containsString("Unsupported kind of image"));
        assertThat(verifier.verifyVirtualMachineImage("UK South", "storage", new AzureImage() {
        }), containsString("Unsupported kind of image"));
    }

    @Test
    void adminPasswordsMustMeetAzureRequirements() {
        assertThat(TemplateVerifier.verifyAdminPassword("Adm1n-Passw0rd!"), equalTo(OK));
        assertThat(TemplateVerifier.verifyAdminPassword(""),
                equalTo(Messages.Azure_GC_Template_PWD_Null_Or_Empty()));
        assertThat(TemplateVerifier.verifyAdminPassword("short"), equalTo(Messages.Azure_GC_Template_PWD_Not_Valid()));
        assertThat(TemplateVerifier.verifyAdminPassword("alllowercaseletters"),
                equalTo(Messages.Azure_GC_Template_PWD_Not_Valid()));
    }

    @Test
    void sshCredentialsNeedOneValidPrivateKey() throws IOException {
        String key;
        try (InputStream stream = getClass().getResourceAsStream("deployment/admin-key.pem")) {
            key = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(TemplateVerifier.verifySSHKey(List.of(key), null), equalTo(OK));
        assertThat(TemplateVerifier.verifySSHKey(List.of(), null),
                equalTo(Messages.AzureVMManagementServiceDelegate_SSH_Missing_Key()));
        assertThat(TemplateVerifier.verifySSHKey(List.of(key, key), null),
                equalTo(Messages.AzureVMManagementServiceDelegate_SSH_Multiple_Keys_Found()));
        assertThat(TemplateVerifier.verifySSHKey(List.of("not a key"), Secret.fromString("")),
                equalTo(Messages.AzureVMManagementServiceDelegate_SSH_Invalid_Key_Format()));
    }

    @Test
    void jvmOptionsMustBeOptions() {
        assertThat(TemplateVerifier.verifyJvmOptions(""), equalTo(OK));
        assertThat(TemplateVerifier.verifyJvmOptions("-Xmx1g"), equalTo(OK));
        assertThat(TemplateVerifier.verifyJvmOptions("Xmx1g"), equalTo(Messages.Azure_GC_JVM_Option_Err()));
    }

    @Test
    void sshConfigMustParse() {
        assertThat(TemplateVerifier.verifySshConfig(""), equalTo(OK));
        assertThat(TemplateVerifier.verifySshConfig("Host *\n  StrictHostKeyChecking no\n"), equalTo(OK));
    }
}
