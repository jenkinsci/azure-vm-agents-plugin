package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.sameInstance;

import com.microsoft.azure.vmagent.builders.AzureVMTemplateBuilder;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.resources.AzureStorageAccount;
import com.microsoft.azure.vmagent.resources.ExistingStorageAccount;
import com.microsoft.azure.vmagent.resources.NewStorageAccount;
import com.microsoft.azure.vmagent.util.Constants;
import org.apache.commons.lang3.reflect.FieldUtils;
import org.apache.commons.lang3.reflect.MethodUtils;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class StorageAccountEntraIdTest {

    @Test
    void newStorageAccountKeepsEntraAuthentication(@SuppressWarnings("unused") JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", "UK South", "Standard_D2s_v5", "creds",
                new BuiltInImage(Constants.UBUNTU_2404_LTS));
        // as older configuration stores it
        FieldUtils.writeField(template, "storageAccount", null, true);
        FieldUtils.writeField(template, "useEntraIdForStorageAccount", true, true);
        MethodUtils.invokeMethod(template, true, "readResolve");

        AzureStorageAccount account = template.getStorageAccount();
        assertThat(account, instanceOf(NewStorageAccount.class));
        assertThat(account.isUseEntraId(), is(true));

        // saving the form or importing the configuration sets it again
        template.setStorageAccount(account);
        assertThat(template.isUseEntraIdForStorageAccount(), is(true));
    }

    @Test
    void copyingATemplateKeepsEntraAuthentication(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", "UK South", "Standard_D2s_v5", "creds",
                new BuiltInImage(Constants.UBUNTU_2404_LTS));
        ExistingStorageAccount account = new ExistingStorageAccount("scripts");
        account.setUseEntraId(true);
        template.setStorageAccount(account);

        AzureVMAgentTemplate copy = new AzureVMTemplateBuilder(template).withName("copy").build();
        assertThat(copy.getStorageAccount(), is(account));
        // a copy of its own
        assertThat(copy.getStorageAccount(), not(sameInstance(account)));
    }

    @Test
    void changingTheAccountOfACopyBeingBuiltLeavesTheTemplate(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", "UK South", "Standard_D2s_v5", "creds",
                new BuiltInImage(Constants.UBUNTU_2404_LTS));
        ExistingStorageAccount account = new ExistingStorageAccount("scripts");
        account.setUseEntraId(true);
        template.setStorageAccount(account);

        AzureVMTemplateBuilder builder = new AzureVMTemplateBuilder(template);
        builder.getStorageAccount().setUseEntraId(false);
        assertThat(template.isUseEntraIdForStorageAccount(), is(true));
        assertThat(builder.build().isUseEntraIdForStorageAccount(), is(false));
    }
}
