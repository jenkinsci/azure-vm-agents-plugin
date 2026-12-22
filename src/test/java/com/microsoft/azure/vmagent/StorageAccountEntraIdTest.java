package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;

import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.resources.AzureStorageAccount;
import com.microsoft.azure.vmagent.resources.NewStorageAccount;
import com.microsoft.azure.vmagent.util.Constants;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class StorageAccountEntraIdTest {

    @Test
    void newStorageAccountKeepsEntraAuthentication(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", "UK South", "Standard_D2s_v5", "creds",
                new BuiltInImage(Constants.UBUNTU_2404_LTS));
        // as older configuration stores it
        template.setUseEntraIdForStorageAccount(true);

        AzureStorageAccount account = template.getStorageAccount();
        assertThat(account, instanceOf(NewStorageAccount.class));
        assertThat(account.isUseEntraId(), is(true));

        // saving the form or importing the configuration sets it again
        template.setStorageAccount(account);
        assertThat(template.isUseEntraIdForStorageAccount(), is(true));
    }
}
