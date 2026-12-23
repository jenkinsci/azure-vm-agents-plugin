// Reorders the agent templates: by their drag handles, or with Move up and Move down in their menus
document.addEventListener("DOMContentLoaded", () => {
  const templates = document.querySelector(".azure-vm-templates.with-drag-drop");
  if (!templates) {
    return;
  }

  function showSaveButton() {
    document
      .querySelectorAll(".jenkins-bottom-app-bar__shadow, #bottom-sticker")
      .forEach((element) => element.classList.remove("jenkins-hidden"));
  }

  window.registerSortableDragDrop(templates, showSaveButton);

  // the menus are copied from templates when they open, so their buttons are found from the document
  document.addEventListener("click", (event) => {
    const button = event.target.closest("[data-azure-vm-move]");
    if (!button) {
      return;
    }
    const template = document.getElementById("template_" + button.dataset.template);
    if (!template) {
      return;
    }
    if (button.dataset.azureVmMove === "up" && template.previousElementSibling) {
      template.previousElementSibling.before(template);
      showSaveButton();
    } else if (button.dataset.azureVmMove === "down" && template.nextElementSibling) {
      template.nextElementSibling.after(template);
      showSaveButton();
    }
    template.scrollIntoView({ block: "nearest" });
    // closes the menu
    document.body.click();
  });
});
