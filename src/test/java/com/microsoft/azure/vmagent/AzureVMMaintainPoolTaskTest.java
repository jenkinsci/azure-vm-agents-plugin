package com.microsoft.azure.vmagent;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class AzureVMMaintainPoolTaskTest {

    @Test
    void disabledTemplatesAreNotMaintained(JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(
                "pool", null, "linux", null, null, null, null, null, null, null, null, "1",
                null, "basic", null, null, null, null, null, null, null, null, null, null, null,
                new AzureVMCloudPoolRetentionStrategy(1, 2), false);
        template.setTemplateDisabled(true);
        j.jenkins.clouds.add(new AzureVMCloud("azure", null, "10", null, null, null, null, List.of(template)));
        AzureVMMaintainPoolTask task = spy(new AzureVMMaintainPoolTask());
        doNothing().when(task).maintain(any(), any());

        task.execute(null);

        verify(task, never()).maintain(any(), any());
    }
}
