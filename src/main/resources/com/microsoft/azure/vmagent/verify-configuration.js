/*
 * Verifies an agent template or cloud as it is in the form: posts the whole form, like saving it, to the
 * descriptor's verifyConfiguration method and shows the result.
 */
Behaviour.specify("button.azure-vm-verify", "azure-vm-verify", 0, function (button) {
  const result = button.parentElement.querySelector(".azure-vm-verify__result");
  button.addEventListener("click", function () {
    const form = button.closest("form");
    buildFormTree(form);
    const body = new URLSearchParams();
    body.append("json", form.querySelector("input[name='json']").value);
    result.textContent = button.dataset.progress;
    button.disabled = true;
    fetch(button.dataset.url, {
      method: "POST",
      headers: crumb.wrap({ "Content-Type": "application/x-www-form-urlencoded" }),
      body: body,
    })
      .then((response) => {
        if (!response.ok) {
          throw new Error(response.status + " " + response.statusText);
        }
        return response.text();
      })
      .then((html) => {
        // a FormValidation, rendered by Jenkins; its "show details" link needs its behaviour
        result.innerHTML = html;
        Behaviour.applySubtree(result, true);
      })
      .catch((error) => {
        result.textContent = String(error);
      })
      .finally(() => {
        button.disabled = false;
      });
  });
});
