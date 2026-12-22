package com.microsoft.azure.vmagent.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;

/**
 * The names of the storage accounts the plugin creates for templates that don't name one.
 */
@Restricted(NoExternalUse.class)
public final class StorageAccountNames {

    private static final Logger LOGGER = Logger.getLogger(StorageAccountNames.class.getName());

    private static final int GEN_STORAGE_ACCOUNT_UID_LENGTH = 22;

    private StorageAccountNames() {
    }

    /**
     * @return a name made from the resource group and template names, the same each time for the same names
     */
    public static String generate(String resourceGroupName, String templateName) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            if (null != templateName) {
                md.update(templateName.getBytes(StandardCharsets.UTF_8));
            }
            if (null != resourceGroupName) {
                md.update(resourceGroupName.getBytes(StandardCharsets.UTF_8));
            }

            String uid = Base64.getEncoder().encodeToString(md.digest());
            uid = uid.substring(0, GEN_STORAGE_ACCOUNT_UID_LENGTH);
            uid = uid.toLowerCase();
            uid = uid.replaceAll("[^a-z0-9]", "a");
            return "jn" + uid;
        } catch (NoSuchAlgorithmException e) {
            LOGGER.log(Level.WARNING,
                    "Could not generate UID from the resource group name. "
                            + "Will fallback on using the resource group name.",
                    e);
            return "";
        }
    }
}
