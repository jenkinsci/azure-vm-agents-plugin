package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

class AzureVMManagementServiceDelegateSpotTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void spotInstanceWithMaximumPrice() throws IOException {
        JsonNode template = loadTemplate();

        AzureVMManagementServiceDelegate.addSpotInstance(template, 0.05);

        JsonNode properties = virtualMachine(template).get("properties");
        assertThat(properties.get("priority").asText(), is("Spot"));
        assertThat(properties.get("evictionPolicy").asText(), is("Delete"));
        assertThat(properties.get("billingProfile").get("maxPrice").asDouble(), is(0.05));
    }

    @Test
    void spotInstanceWithoutMaximumPricePaysUpToTheRegularPrice() throws IOException {
        JsonNode template = loadTemplate();

        AzureVMManagementServiceDelegate.addSpotInstance(template, null);

        JsonNode properties = virtualMachine(template).get("properties");
        assertThat(properties.get("priority").asText(), is("Spot"));
        assertThat(properties.get("billingProfile"), nullValue());
    }

    @Test
    void maximumPriceMustBePositive() {
        AzureVMAgentTemplate agentTemplate = new AzureVMAgentTemplate("spot", null, null, null, null);
        agentTemplate.setSpotMaxPrice(0.0);
        assertThat(agentTemplate.getSpotMaxPrice(), nullValue());
        agentTemplate.setSpotMaxPrice(-1.0);
        assertThat(agentTemplate.getSpotMaxPrice(), nullValue());
        agentTemplate.setSpotMaxPrice(0.12);
        assertThat(agentTemplate.getSpotMaxPrice(), is(0.12));
    }

    private static JsonNode loadTemplate() throws IOException {
        try (InputStream in = AzureVMManagementServiceDelegate.class.getResourceAsStream(
                "/referenceImageIDTemplateWithManagedDisk.json")) {
            return MAPPER.readTree(in);
        }
    }

    private static JsonNode virtualMachine(JsonNode template) {
        for (JsonNode resource : template.get("resources")) {
            if (resource.get("type").asText().contains("virtualMachine")) {
                return resource;
            }
        }
        throw new AssertionError("template has no virtual machine resource");
    }
}
