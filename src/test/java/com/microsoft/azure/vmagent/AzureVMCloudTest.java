package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.azure.vmagent.resources.ExistingResourceGroup;
import com.microsoft.azure.vmagent.util.AzureUtil;
import java.util.Collections;
import java.util.Map;
import net.sf.json.JSONObject;
import org.junit.jupiter.api.Test;

class AzureVMCloudTest {

    @Test
    void verifyChecksTheDeploymentTimeoutAsSubmitted() {
        String zero = AzureVMCloud.DescriptorImpl.submittedDeploymentTimeout(
                JSONObject.fromObject("{\"deploymentTimeout\": \"0\"}"));
        assertThat(zero, equalTo("0"));
        assertThat(AzureUtil.isValidTimeOut(zero), equalTo(false));
        String empty = AzureVMCloud.DescriptorImpl.submittedDeploymentTimeout(new JSONObject());
        assertThat(AzureUtil.isValidTimeOut(empty), equalTo(true));
    }


    @Test
    void setCurrentVirtualMachineCountGivenNullThenSetsNull() {
        // Given
        final AzureVMCloud instance = mkInstance();
        final String templateName = "myTemplate";
        final AzureVMAgentTemplate template = mkTemplate(templateName);
        final Map<String, Integer> vmCount = null;
        final int expectedCloud = 0;
        final int expectedTemplate = 0;

        // When
        instance.setCurrentVirtualMachineCount(vmCount);

        // Then
        final int actualCloud = instance.getApproximateVirtualMachineCount();
        assertThat(actualCloud, equalTo(expectedCloud));
        final int actualTemplate = instance.getApproximateVirtualMachineCountForTemplate(template);
        assertThat(actualTemplate, equalTo(expectedTemplate));
    }

    @Test
    void setCurrentVirtualMachineCountGivenEmptyThenSetsNull() {
        // Given
        final AzureVMCloud instance = mkInstance();
        final String templateName = "myTemplate";
        final AzureVMAgentTemplate template = mkTemplate(templateName);
        final Map<String, Integer> vmCount = Collections.emptyMap();
        final int expectedCloud = 0;
        final int expectedTemplate = 0;

        // When
        instance.setCurrentVirtualMachineCount(vmCount);

        // Then
        final int actualCloud = instance.getApproximateVirtualMachineCount();
        assertThat(actualCloud, equalTo(expectedCloud));
        final int actualTemplate = instance.getApproximateVirtualMachineCountForTemplate(template);
        assertThat(actualTemplate, equalTo(expectedTemplate));
    }

    @Test
    void setCurrentVirtualMachineCountGivenOneTemplateThenRecordsCount() {
        // Given
        final AzureVMCloud instance = mkInstance();
        final String templateName = "myTemplate";
        final AzureVMAgentTemplate template = mkTemplate(templateName);
        final int templateCount = 123;
        final Map<String, Integer> vmCount = Collections.singletonMap(templateName, templateCount);
        final int expectedCloud = templateCount;
        final int expectedTemplate = templateCount;

        // When
        instance.setCurrentVirtualMachineCount(vmCount);

        // Then
        final int actualCloud = instance.getApproximateVirtualMachineCount();
        assertThat(actualCloud, equalTo(expectedCloud));
        final int actualTemplate = instance.getApproximateVirtualMachineCountForTemplate(template);
        assertThat(actualTemplate, equalTo(expectedTemplate));
    }

    @Test
    void setCurrentVirtualMachineCountGivenNewValuesThenReplacesValues() {
        // Given
        final AzureVMCloud instance = mkInstance();
        final String templateName = "myTemplate";
        final AzureVMAgentTemplate template = mkTemplate(templateName);
        instance.setCurrentVirtualMachineCount(Collections.singletonMap("foo", 234));
        final int templateCount = 123;
        final Map<String, Integer> vmCount = Collections.singletonMap(templateName, templateCount);
        final int expectedCloud = templateCount;
        final int expectedTemplate = templateCount;

        // When
        instance.setCurrentVirtualMachineCount(vmCount);

        // Then
        final int actualCloud = instance.getApproximateVirtualMachineCount();
        assertThat(actualCloud, equalTo(expectedCloud));
        final int actualTemplate = instance.getApproximateVirtualMachineCountForTemplate(template);
        assertThat(actualTemplate, equalTo(expectedTemplate));
    }

    @Test
    void adjustApproximateVirtualMachineCountGivenNegativeAdjustmentThenAdjustsDown() {
        // Given
        final AzureVMCloud instance = mkInstance();
        final String templateName = "myTemplate";
        final AzureVMAgentTemplate template = mkTemplate(templateName);
        final int templateCount = 123;
        final Map<String, Integer> vmCount = Collections.singletonMap(templateName, templateCount);
        final int expectedCloud = 0;
        final int expectedTemplate = 0;
        instance.setCurrentVirtualMachineCount(vmCount);

        // When
        instance.adjustApproximateVirtualMachineCount(-templateCount, template);

        // Then
        final int actualCloud = instance.getApproximateVirtualMachineCount();
        assertThat(actualCloud, equalTo(expectedCloud));
        final int actualTemplate = instance.getApproximateVirtualMachineCountForTemplate(template);
        assertThat(actualTemplate, equalTo(expectedTemplate));
    }

    @Test
    void adjustApproximateVirtualMachineCountGivenPositiveAdjustmentThenAdjustsUp() {
        // Given
        final AzureVMCloud instance = mkInstance();
        final String templateName = "myTemplate";
        final AzureVMAgentTemplate template = mkTemplate(templateName);
        final int templateCount = 123;
        final Map<String, Integer> vmCount = Collections.singletonMap(templateName, templateCount);
        final int expectedCloud = templateCount + 2;
        final int expectedTemplate = templateCount + 2;
        instance.setCurrentVirtualMachineCount(vmCount);

        // When
        instance.adjustApproximateVirtualMachineCount(2, template);

        // Then
        final int actualCloud = instance.getApproximateVirtualMachineCount();
        assertThat(actualCloud, equalTo(expectedCloud));
        final int actualTemplate = instance.getApproximateVirtualMachineCountForTemplate(template);
        assertThat(actualTemplate, equalTo(expectedTemplate));
    }

    @Test
    void adjustApproximateVirtualMachineCountGivenComplexScenarioThenKeepsTrack() {
        // Given
        final AzureVMCloud instance = mkInstance();
        final String template1Name = "myTemplate";
        final AzureVMAgentTemplate template1 = mkTemplate(template1Name);
        final String template2Name = "Template2";
        final AzureVMAgentTemplate template2 = mkTemplate(template2Name);
        final String template3Name = "Template3";
        final AzureVMAgentTemplate template3 = mkTemplate(template3Name);
        final int expectedTemplate1 = 1;
        final int expectedTemplate2 = 2;
        final int expectedTemplate3 = 3;
        final int expectedCloud = expectedTemplate1 + expectedTemplate2 + expectedTemplate3;

        // When
        instance.adjustApproximateVirtualMachineCount(0, template1);
        instance.adjustApproximateVirtualMachineCount(1, template1);
        instance.adjustApproximateVirtualMachineCount(10, template2);
        instance.adjustApproximateVirtualMachineCount(100, template3);
        instance.adjustApproximateVirtualMachineCount(1, template1);
        instance.adjustApproximateVirtualMachineCount(-10, template2);
        instance.adjustApproximateVirtualMachineCount(100, template3);
        instance.adjustApproximateVirtualMachineCount(-197, template3);
        instance.adjustApproximateVirtualMachineCount(2, template2);
        instance.adjustApproximateVirtualMachineCount(-1, template1);

        // Then
        final int actualCloud = instance.getApproximateVirtualMachineCount();
        assertThat(actualCloud, equalTo(expectedCloud));
        final int actualTemplate1 = instance.getApproximateVirtualMachineCountForTemplate(template1);
        assertThat(actualTemplate1, equalTo(expectedTemplate1));
        final int actualTemplate2 = instance.getApproximateVirtualMachineCountForTemplate(template2);
        assertThat(actualTemplate2, equalTo(expectedTemplate2));
        final int actualTemplate3 = instance.getApproximateVirtualMachineCountForTemplate(template3);
        assertThat(actualTemplate3, equalTo(expectedTemplate3));
    }

    @Test
    void calculateNumberOfAgentsToRequestGivenNoLimitsThenReturnsUnchangedCount() {
        // Given
        final String templateName = "templateName";
        final AzureVMAgentTemplate template = mkTemplate(templateName);
        final AzureVMCloud instance = mkInstance();
        final int numberRequested = 99;
        final int expected = numberRequested;

        // When
        int actual = instance.calculateNumberOfAgentsToRequest(template, numberRequested);

        // Then
        assertThat(actual, equalTo(expected));
    }

    @Test
    void calculateNumberOfAgentsToRequestGivenHighLimitsThenReturnsUnchangedCount() {
        // Given
        final String templateName = "templateName";
        final AzureVMAgentTemplate template = mkTemplate(templateName);
        final AzureVMCloud instance = mkInstance(321);
        template.setMaxVirtualMachinesLimit(123);
        final int numberRequested = 99;
        final int expected = numberRequested;

        // When
        int actual = instance.calculateNumberOfAgentsToRequest(template, numberRequested);

        // Then
        assertThat(actual, equalTo(expected));
    }

    @Test
    void calculateNumberOfAgentsToRequestGivenTemplateLimitThenReturnsTemplateRemainder() {
        // Given
        final String templateName = "templateName";
        final AzureVMAgentTemplate template = mkTemplate(templateName);
        final AzureVMCloud instance = mkInstance();
        template.setMaxVirtualMachinesLimit(123);
        instance.adjustApproximateVirtualMachineCount(100, template);
        final int numberRequested = 99;
        final int expected = 23;

        // When
        int actual = instance.calculateNumberOfAgentsToRequest(template, numberRequested);

        // Then
        assertThat(actual, equalTo(expected));
    }

    @Test
    void calculateNumberOfAgentsToRequestGivenCloudLimitThenReturnsCloudRemainder() {
        // Given
        final String templateName = "templateName";
        final AzureVMAgentTemplate template = mkTemplate(templateName);
        final AzureVMCloud instance = mkInstance(321);
        instance.adjustApproximateVirtualMachineCount(300, mkTemplate("otherTemplate"));
        final int numberRequested = 99;
        final int expected = 21;

        // When
        int actual = instance.calculateNumberOfAgentsToRequest(template, numberRequested);

        // Then
        assertThat(actual, equalTo(expected));
    }

    @Test
    void calculateNumberOfAgentsToRequestGivenBothCloudAndTemplateLimitThenReturnsLowerRemainder() {
        // Given
        final String templateName = "templateName";
        final AzureVMAgentTemplate template = mkTemplate(templateName);
        final AzureVMCloud instance = mkInstance(321);
        instance.adjustApproximateVirtualMachineCount(200, mkTemplate("otherTemplate"));
        template.setMaxVirtualMachinesLimit(123);
        instance.adjustApproximateVirtualMachineCount(100, template);
        final int numberRequested = 99;
        final int expected = 21;

        // When
        int actual = instance.calculateNumberOfAgentsToRequest(template, numberRequested);

        // Then
        assertThat(actual, equalTo(expected));
    }

    @Test
    void calculateNumberOfAgentsToRequestGivenTooLowLimitThenReturnsZero() {
        // Given
        final String templateName = "templateName";
        final AzureVMAgentTemplate template = mkTemplate(templateName);
        final AzureVMCloud instance = mkInstance(100);
        instance.adjustApproximateVirtualMachineCount(100, template);
        template.setMaxVirtualMachinesLimit(100);
        final int numberRequested = 99;
        final int expected = 0;

        // When
        int actual = instance.calculateNumberOfAgentsToRequest(template, numberRequested);

        // Then
        assertThat(actual, equalTo(expected));
    }

    private static AzureVMAgentTemplate mkTemplate(final String templateName) {
        return new AzureVMAgentTemplate(templateName, null, null, null, null);
    }

    private static AzureVMCloud mkInstance(int maxVMsLimitForCloud) {
        return new AzureVMCloud(null, null, Integer.toString(maxVMsLimitForCloud), null, null, null, null, null);
    }

    private static AzureVMCloud mkInstance() {
        return mkInstance(0);
    }

    @Test
    void aTemplateThatWasReplacedAlreadyIsNotReplacedAgain() {
        AzureVMCloud cloud = new AzureVMCloud("azure", "azure-cred", new ExistingResourceGroup("agents-rg"));
        AzureVMAgentTemplate original = new AzureVMAgentTemplate("linux", null, null, "admin", null);
        AzureVMAgentTemplate other = new AzureVMAgentTemplate("windows", null, null, "admin", null);
        cloud.setVmTemplates(java.util.List.of(original, other));

        // two saves of the same template at the same time
        assertTrue(cloud.replaceTemplate(original, new AzureVMAgentTemplate("linux", null, null, "admin", null)));
        assertFalse(cloud.replaceTemplate(original, new AzureVMAgentTemplate("linux", null, null, "admin", null)));
        // nor renamed to another template's name
        assertFalse(cloud.replaceTemplate(other, new AzureVMAgentTemplate("linux", null, null, "admin", null)));

        assertEquals(java.util.List.of("linux", "windows"),
                cloud.getVmTemplates().stream().map(AzureVMAgentTemplate::getTemplateName).toList());
    }
}
