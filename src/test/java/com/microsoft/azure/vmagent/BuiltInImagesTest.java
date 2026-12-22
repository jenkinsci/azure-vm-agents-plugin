package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.in;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.blankOrNullString;

import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.util.Constants;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BuiltInImagesTest {

    @Test
    void templatesWithoutABuiltInImageFindNothing() {
        assertThat(BuiltInImages.PROPERTIES.get(null), nullValue());
        assertThat(BuiltInImages.TOOL_SCRIPTS.get(null), nullValue());
    }

    @Test
    void everyOfferedImageHasItsImageAndToolScripts() {
        assertThat(BuiltInImage.NAMES, everyItem(in(BuiltInImages.PROPERTIES.keySet())));
        for (String image : BuiltInImage.NAMES) {
            Map<String, String> properties = BuiltInImages.PROPERTIES.get(image);
            for (String key : List.of(Constants.DEFAULT_IMAGE_PUBLISHER, Constants.DEFAULT_IMAGE_OFFER,
                    Constants.DEFAULT_IMAGE_SKU, Constants.DEFAULT_DOCKER_IMAGE_SKU, Constants.DEFAULT_OS_TYPE)) {
                assertThat(image + " " + key, properties.get(key), not(blankOrNullString()));
            }

            boolean windows = Constants.OS_TYPE_WINDOWS.equals(properties.get(Constants.DEFAULT_OS_TYPE));
            Map<String, String> scripts = BuiltInImages.TOOL_SCRIPTS.get(image);
            List<String> tools = windows
                    ? List.of(Constants.INSTALL_JAVA, Constants.INSTALL_MAVEN, Constants.INSTALL_QEMU,
                            Constants.INSTALL_GIT, Constants.INSTALL_JNLP)
                    : List.of(Constants.INSTALL_JAVA, Constants.INSTALL_MAVEN, Constants.INSTALL_QEMU,
                            Constants.INSTALL_GIT, Constants.INSTALL_DOCKER);
            for (String tool : tools) {
                assertThat(image, scripts, hasKey(tool));
                assertThat(image + " " + tool, scripts.get(tool), not(blankOrNullString()));
            }
        }
    }
}
