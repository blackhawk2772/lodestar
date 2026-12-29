AppSettingsPage({
  build({ settingsStorage }) {
    const sportOptions = [
      { name: "Hiking", value: "Hiking" },
      { name: "Cycling", value: "Cycling" },
      { name: "Running", value: "Running" },
      { name: "Generic", value: "Generic" },
    ];

    return Section(
      {},
      [
        TextInput({
          label: "Display name",
          settingsKey: "display_name",
          placeholder: "e.g. Alex",
        }),
        TextInput({
          label: "Join code (leave blank to Create as Host)",
          settingsKey: "join_code",
          placeholder: "e.g. K7M-9PX",
        }),
        TextInput({
          label: "Backend base URL",
          settingsKey: "backend_base_url",
          placeholder: "https://lodestar-backend.fly.dev",
        }),
        Toggle({
          label: "Record local activity on watch (off by default)",
          settingsKey: "record_activity",
          value: settingsStorage.getItem("record_activity") === "true",
        }),
        Select({
          label: "Local activity sport",
          settingsKey: "activity_sport",
          options: sportOptions,
          onSelect: (val) => {
            settingsStorage.setItem("activity_sport", val);
          },
        }),
      ],
    );
  },
});
