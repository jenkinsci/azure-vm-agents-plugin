/*
 Copyright 2016 Microsoft, Inc.

 Licensed under the Apache License, Version 2.0 (the "License");
 you may not use this file except in compliance with the License.
 You may obtain a copy of the License at

 http://www.apache.org/licenses/LICENSE-2.0

 Unless required by applicable law or agreed to in writing, software
 distributed under the License is distributed on an "AS IS" BASIS,
 WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 See the License for the specific language governing permissions and
 limitations under the License.
 */
package com.microsoft.azure.vmagent.util;

import java.util.List;

public final class Constants {

    public static final String PLUGIN_NAME = "AzureJenkinsVMAgent";

    public static final int DEFAULT_SSH_PORT = 22;

    public static final int DEFAULT_RDP_PORT = 3389;

    public static final String BLOB = "blob";

    public static final String TABLE = "table";

    public static final String QUEUE = "queue";

    public static final String CONFIG_CONTAINER_NAME = "jenkinsconfig";

    public static final String HTTP_PROTOCOL_PREFIX = "http://";

    public static final String BASE_URI_SUFFIX = ".core.windows.net/";

    public static final String FWD_SLASH = "/";

    public static final String BLOB_ENDPOINT_PREFIX = ".";

    public static final int DEFAULT_MAX_VM_LIMIT = 10;

    public static final int DEFAULT_DEPLOYMENT_TIMEOUT_SEC = 1200;

    public static final int DEFAULT_IDLE_TIME = 60;

    public static final int MILLIS_IN_SECOND = 1000;

    public static final int MILLIS_IN_MINUTE = 60 * MILLIS_IN_SECOND;

    public static final String DEFAULT_MANAGEMENT_URL = "https://management.core.windows.net/";

    public static final String DEFAULT_AUTHENTICATION_ENDPOINT = "https://login.microsoftonline.com/";

    public static final String DEFAULT_RESOURCE_MANAGER_ENDPOINT = "https://management.azure.com/";

    public static final String DEFAULT_GRAPH_ENDPOINT = "https://graph.windows.net/";

    public static final String AZURE_CLOUD_DISPLAY_NAME = "Azure VM Agents";

    public static final String AZURE_VM_AGENT_CLOUD_DISPLAY_NAME = "Azure VM Agent";

    public static final String AZURE_CLOUD_PREFIX = "AzureVMAgents-";

    public static final String STORAGE_ACCOUNT_PREFIX = "jenkins";

    public static final String UNVERIFIED = "unverified";

    public static final String VERIFIED_PASS = "pass";

    public static final String VERIFIED_FAILED = "failed";


    /**
     * OS Types.
     */
    public static final String OS_TYPE_WINDOWS = "Windows";

    public static final String OS_TYPE_LINUX = "Linux";

    /**
     * Windows License Types.
     */
    public static final String LICENSE_TYPE_NONE = "None";
    public static final List<String> NO_LICENSE_TYPE = List.of(LICENSE_TYPE_NONE, "Classic");

    public static final String LICENSE_TYPE_WINDOWS_CLIENT = "Windows_Client";

    public static final String LICENSE_TYPE_WINDOWS_SERVER = "Windows_Server";

    /**
     * Usage types for template names.
     **/
    public static final String USAGE_TYPE_DEPLOYMENT = "Deployment";

    /**
     * VM/Deployment name date formats.
     **/
    public static final int VM_NAME_HASH_LENGTH = 6;
    public static final String DEPLOYMENT_NAME_DATE_FORMAT = "MMddHHmmssSSS";

    /**
     * Agent launch methods.
     */
    public static final String LAUNCH_METHOD_JNLP = "JNLP";

    public static final String LAUNCH_METHOD_SSH = "SSH";

    public static final int MAX_PROV_RETRIES = 20;

    /**
     * Image top level type.
     */
    public static final String IMAGE_TOP_LEVEL_BASIC = "basic";
    public static final String IMAGE_TOP_LEVEL_ADVANCED = "advanced";

    /**
     * Built In Image.
     */
    public static final String WINDOWS_SERVER_2025 = "Windows Server 2025";
    public static final String WINDOWS_SERVER_2022 = "Windows Server 2022";
    public static final String WINDOWS_SERVER_2019 = "Windows Server 2019";
    public static final String WINDOWS_SERVER_2016 = "Windows Server 2016";
    /** No longer offered: out of support, and has no Java 25 package. Templates using it move to 22.04. */
    public static final String UBUNTU_2004_LTS = "Ubuntu 20.04 LTS";
    public static final String UBUNTU_2204_LTS = "Ubuntu 22.04 LTS";
    public static final String UBUNTU_2404_LTS = "Ubuntu 24.04 LTS";
    public static final String UBUNTU_2604_LTS = "Ubuntu 26.04 LTS";

    /**
     * ResourceGroup reference type.
     */
    public static final String RESOURCE_GROUP_REFERENCE_TYPE_NEW = "new";
    public static final String RESOURCE_GROUP_REFERENCE_TYPE_EXISTING = "existing";

    /**
     * Default Image Properties.
     */
    public static final String DEFAULT_IMAGE_ID = "defaultImageId";
    public static final String DEFAULT_IMAGE_PUBLISHER = "defaultImagePublisher";
    public static final String DEFAULT_IMAGE_OFFER = "defaultImageOffer";
    public static final String DEFAULT_IMAGE_SKU = "defaultImageSku";
    /**
     * @deprecated built-in images use the same image with Docker, which is installed by a script on Ubuntu and
     *     not offered on Windows
     */
    @Deprecated
    public static final String DEFAULT_DOCKER_IMAGE_SKU = "defaultDockerImageSku";
    public static final String DEFAULT_IMAGE_VERSION = "defaultImageVersion";
    public static final String DEFAULT_GALLERY_NAME = "defaultGalleryName";
    public static final String DEFAULT_GALLERY_IMAGE_DEFINITION = "defaultGalleryImageDefinition";
    public static final String DEFAULT_GALLERY_IMAGE_VERSION = "defaultGalleryImageVersion";
    public static final String DEFAULT_GALLERY_SUBSCRIPTION_ID = "defaultGallerySubscriptionId";
    public static final String DEFAULT_GALLERY_RESOURCE_GROUP = "defaultGalleryResourceGroup";
    public static final String DEFAULT_OS_TYPE = "defaultOsType";
    public static final String DEFAULT_LAUNCH_METHOD = "defaultLaunchMethod";
    public static final String DEFAULT_PRE_INSTALL_SSH = "defaultPreInstallSsh";

    /**
     * Build In Tools.
     */
    public static final String INSTALL_JAVA = "Java";
    public static final String INSTALL_MAVEN = "Maven";
    public static final String INSTALL_QEMU = "QEMU";
    public static final String INSTALL_GIT = "Git";
    public static final String INSTALL_DOCKER = "Docker";
    public static final String INSTALL_JNLP = "Jnlp";

    /**
     * Error codes.
     */
    public static final String ERROR_CODE_RESOURCE_NF = "ResourceNotFound";

    public static final String ERROR_CODE_CONFLICT = "ConflictError";

    public static final String ERROR_CODE_BAD_REQUEST = "BadRequest";

    public static final String ERROR_CODE_FORBIDDEN = "Forbidden";

    public static final String ERROR_CODE_SERVICE_EXCEPTION = "ServiceException";

    public static final String ERROR_CODE_UNKNOWN_HOST = "UnknownHostException";

    /**
     * End points.
     */
    public static final String PROTOCOL_TCP = "tcp";

    public static final String EP_SSH_NAME = "ssh";

    public static final String EP_RDP_NAME = "rdp";

    /**
     * Status messages.
     */
    public static final String OP_SUCCESS = "Success";

    /**
     * Provisioning failure reasons.
     */
    public static final String JNLP_POST_PROV_LAUNCH_FAIL
            = "Provisioning Failure: JNLP agent failed to connect. Make sure that "
            + "agent node is able to reach controller and necessary firewall rules are configured";

    public static final String AGENT_POST_PROV_JAVA_NOT_FOUND
            = "Post Provisioning Failure: Java runtime not found. At a minimum init script "
            + " should ensure that java runtime is installed";

    public static final String AGENT_POST_PROV_AUTH_FAIL
            = "Post Provisioning Failure: Not able to authenticate via username and "
            + " Image may not be supporting password authentication , marking template has disabled";

    public static final String AGENT_POST_PROV_NULL_COMPUTER
            = "Post Provisioning Failure: 'Computer' was null";

    public static final String AGENT_POST_PROV_CONN_FAIL
            = "Post Provisioning Failure: Not able to connect to agent machine. "
            + "Ensure that ssh server is configured properly";

    public static final String REG_EX_DIGIT = "\\d+";

    /**
     * Role Status.
     */
    public static final String PROVISIONING_OR_DEPROVISIONING_VM_STATUS = "PROVISIONING_OR_DEPROVISIONING";

    public static final String UPDATING_VM_STATUS = "UPDATING";

    public static final String DEFAULT_RESOURCE_GROUP_NAME = "jenkins";

    public static final String DEFAULT_VNET_ADDRESS_MASK = "10.0.0.0/16";

    public static final String DEFAULT_SUBNET_ADDRESS_MASK = "10.0.0.0/24";

    public static final String DEFAULT_VNET_NAME = "jenkinsarm-vnet";

    public static final String DEFAULT_SUBNET_NAME = "jenkinsarm-snet";

    public static final String DEFAULT_RESOURCE_GROUP_PATTERN = "^[a-zA-Z0-9][a-zA-Z\\-\\._0-9]{0,62}[a-zA-Z0-9]$";

    public static final String AZURE_JENKINS_TAG_NAME = "JenkinsManagedTag";

    public static final String AZURE_JENKINS_TAG_VALUE = "ManagedByAzureVMAgents";

    public static final String AZURE_RESOURCES_TAG_NAME = "JenkinsResourceTag";

    public static final String AZURE_CLOUD_TAG_NAME = "JenkinsCloudTag";

    /** The VM a resource of an agent belongs to, so that the clean up keeps the resources of the agents it keeps. */
    public static final String AZURE_VM_NAME_TAG_NAME = "JenkinsVMName";

    public static final String AZURE_TEMPLATE_TAG_NAME = "JenkinsTemplateTag";

    public static final long AZURE_DEPLOYMENT_TIMEOUT = 2 * 60 * 60; //in seconds

    public static final String VERSION_LATEST = "latest";

    /**
     * AI constants.
     */
    public static final String AI_VM_AGENT = "VMAgent";

    /**
     * Default parameters.
     */
    public static final int DEFAULT_IDLE_RETENTION_TIME = 60;

    private Constants() {
        // hide constructor
    }
}
