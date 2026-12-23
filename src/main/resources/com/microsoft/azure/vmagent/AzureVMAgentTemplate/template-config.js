/*
 * Behaviour of the agent template form.
 *
 * Keeps the operating system of an agent template in step with its image:
 * a built-in image decides the operating system, so it is selected for the user and locked.
 */
Behaviour.specify(".azure-vm-operating-system", "azure-vm-operating-system", 0, function (container) {
  const form = container.closest("form");
  const osSelect = container.querySelector("select.dropdownList");
  const image = form && form.querySelector(".azure-vm-image");
  const imageSelect = image && image.querySelector("select.dropdownList");
  if (!osSelect || !imageSelect) {
    return;
  }
  const windowsImages = (container.dataset.windowsImages || "").split(",");
  const launcher = form.querySelector(".azure-vm-launcher");

  function selectOs(osName) {
    const index = Array.from(osSelect.options).findIndex((option) => option.textContent.trim() === osName);
    if (index >= 0 && osSelect.selectedIndex !== index) {
      osSelect.selectedIndex = index;
      if (!osSelect.hasAttribute("data-read-only")) {
        // a disabled select gets no change event in some browsers; sync disables it again
        osSelect.disabled = false;
      }
      osSelect.dispatchEvent(new Event("change"));
    }
  }

  const launcherSelect = launcher && launcher.querySelector("select.dropdownList");

  function isInbound() {
    const selected = launcherSelect && launcherSelect.options[launcherSelect.selectedIndex];
    return selected != null && selected.textContent.trim() === launcher.dataset.inbound;
  }

  function setClass(name, on) {
    // classList.toggle with a second argument is not supported everywhere, e.g. HtmlUnit
    if (on) {
      container.classList.add(name);
    } else {
      container.classList.remove(name);
    }
  }

  function sync() {
    const selected = imageSelect.options[imageSelect.selectedIndex];
    // a scale set has its own image, so the image chosen here, built-in by default, decides nothing
    const builtIn =
      !usesScaleSet(form) && selected != null && selected.textContent.trim() === image.dataset.builtIn;
    // the block of an image type is only rendered once it is selected
    const builtInImage = image.querySelector(".azure-vm-built-in-image select");
    if (builtIn && builtInImage && builtInImage.value) {
      selectOs(windowsImages.includes(builtInImage.value) ? "Windows" : "Linux");
    }
    // Docker is only installed on the Ubuntu images
    const docker = image.querySelector(".azure-vm-built-in-image-docker");
    if (docker && builtInImage) {
      docker.hidden = windowsImages.includes(builtInImage.value);
    }
    // the select only picks which block is submitted, it has no value of its own, so disabling it is safe
    if (!osSelect.hasAttribute("data-read-only")) {
      osSelect.disabled = builtIn;
    }
    // settings that do not apply to built-in images, e.g. installing OpenSSH, which they always do
    setClass("azure-vm-operating-system--built-in", builtIn);
    // settings for the inbound launch method, which built-in images do not use
    setClass("azure-vm-operating-system--inbound", !builtIn && isInbound());
    // built-in images are always launched over SSH
    if (launcher) {
      launcher.hidden = builtIn;
    }
    // built-in images install Java, so the warning about an empty init script does not apply to them
    if (builtIn) {
      form.classList.add("azure-vm-template--built-in");
    } else {
      form.classList.remove("azure-vm-template--built-in");
    }
  }

  if (osSelect.disabled) {
    // read-only mode
    osSelect.setAttribute("data-read-only", "true");
  }

  image.addEventListener("change", sync);
  if (launcherSelect) {
    launcherSelect.addEventListener("change", sync);
  }
  image.addEventListener("azure-vm-built-in-image-rendered", sync);
  form.addEventListener("azure-vm-scale-set-changed", sync);
  sync();
});

function usesScaleSet(form) {
  const checkbox = form.querySelector(".azure-vm-scale-set input.optional-block-control");
  return checkbox != null && checkbox.checked;
}

/*
 * Hides the settings that describe the virtual machines while the template uses a scale set, which describes
 * them instead.
 */
Behaviour.specify(".azure-vm-scale-set input.optional-block-control", "azure-vm-scale-set", 0, function (checkbox) {
  const form = checkbox.closest("form");
  if (!form) {
    return;
  }

  function sync() {
    form.querySelectorAll(".azure-vm-not-for-scale-set").forEach((section) => {
      section.hidden = checkbox.checked;
    });
    form.dispatchEvent(new Event("azure-vm-scale-set-changed"));
  }

  checkbox.addEventListener("change", sync);
  sync();
});

Behaviour.specify(".azure-vm-built-in-image select", "azure-vm-built-in-image", 0, function (select) {
  select.dispatchEvent(new Event("azure-vm-built-in-image-rendered", { bubbles: true }));
});

/*
 * Offers sample initialization scripts while the script is empty, like the Pipeline script editor.
 */
Behaviour.specify(".azure-vm-init-script__samples", "azure-vm-init-script-samples", 0, function (samples) {
  const textarea = samples.closest(".azure-vm-init-script").querySelector("textarea");
  if (!textarea) {
    return;
  }

  function sync() {
    samples.hidden = textarea.value !== "" || textarea.disabled || textarea.readOnly;
  }

  // only the sample picked last is used, whichever loads first
  let latest = 0;
  samples.addEventListener("change", () => {
    const name = samples.value;
    samples.selectedIndex = 0;
    if (!name) {
      return;
    }
    const request = ++latest;
    fetch(samples.dataset.url + "?name=" + encodeURIComponent(name))
      .then((response) => (response.ok ? response.text() : Promise.reject(response.status)))
      .then((text) => {
        // the user may have started typing, or picked another sample, while the sample loaded
        if (request !== latest || textarea.value !== "" || textarea.disabled || textarea.readOnly) {
          return;
        }
        textarea.value = text;
        textarea.dispatchEvent(new Event("change", { bubbles: true }));
        textarea.dispatchEvent(new Event("input", { bubbles: true }));
        sync();
      })
      .catch((status) => console.warn("Could not load the sample initialization script: " + status));
  });
  textarea.addEventListener("input", sync);
  sync();
});
