/*
 * Copyright 2016 mmitche.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.microsoft.azure.vmagent;

/**
 * Simple class with info from a new Azure deployment.
 *
 * @author mmitche
 */
import edu.umd.cs.findbugs.annotations.CheckForNull;

public class AzureVMDeploymentInfo {
    private String deploymentName;
    private String vmBaseName;
    private int vmCount;
    private final String fetchedInitScript;

    public AzureVMDeploymentInfo(String deploymentName, String vmBaseName, int vmCount) {
        this(deploymentName, vmBaseName, vmCount, null);
    }

    /**
     * @param fetchedInitScript the init script fetched from the template's URL for this deployment, null if the
     *     template has none
     */
    public AzureVMDeploymentInfo(String deploymentName, String vmBaseName, int vmCount,
                                 @CheckForNull String fetchedInitScript) {
        this.deploymentName = deploymentName;
        this.vmBaseName = vmBaseName;
        this.vmCount = vmCount;
        this.fetchedInitScript = fetchedInitScript;
    }

    /**
     * @return the init script fetched for this deployment, so that its agents all get the same one without fetching
     *     it again; null if the template has no URL
     */
    @CheckForNull
    public String getFetchedInitScript() {
        return fetchedInitScript;
    }

    public String getDeploymentName() {
        return deploymentName;
    }

    public String getVmBaseName() {
        return vmBaseName;
    }

    public int getVmCount() {
        return vmCount;
    }
}
