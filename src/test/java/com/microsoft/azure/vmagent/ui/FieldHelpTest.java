package com.microsoft.azure.vmagent.ui;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import com.microsoft.azure.vmagent.image.GalleryImage;
import com.microsoft.azure.vmagent.resources.ExistingStorageAccount;
import com.microsoft.azure.vmagent.resources.NewStorageAccount;
import hudson.model.Describable;
import hudson.model.Descriptor;
import java.net.HttpURLConnection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * Help is found next to the class that has the field, or one of its superclasses, so it is lost when a setting
 * moves to a class of its own and its help stays behind.
 */
@WithJenkins
class FieldHelpTest {

    @Test
    void settingsThatMovedToTheirOwnClassesKeepTheirHelp(JenkinsRule j) throws Exception {
        Map<Class<? extends Describable<?>>, List<String>> fields = Map.of(
                GalleryImage.class,
                List.of("subscriptionId", "resourceGroup", "galleryName", "definition", "version", "specialized"),
                NewStorageAccount.class, List.of("useEntraId"),
                ExistingStorageAccount.class, List.of("useEntraId"));
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            wc.setThrowExceptionOnFailingStatusCode(false);
            for (Map.Entry<Class<? extends Describable<?>>, List<String>> entry : fields.entrySet()) {
                Descriptor<?> descriptor = j.jenkins.getDescriptorOrDie(entry.getKey());
                for (String name : entry.getValue()) {
                    // the URL the form's help button fetches
                    int status = wc.goTo(descriptor.getDescriptorUrl() + "/help/" + name, null)
                            .getWebResponse().getStatusCode();
                    assertThat(entry.getKey().getSimpleName() + "." + name, status, is(HttpURLConnection.HTTP_OK));
                }
            }
        }
    }
}
