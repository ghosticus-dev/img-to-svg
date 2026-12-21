# Contributing

Use [GitHub Issues](https://github.com/ghosticus-dev/img-to-svg/issues) to report problems or discuss a change. Include the platform, application version, steps to reproduce, conversion preset, layer mode and export format where relevant. Use synthetic or redistributable examples and remove personal information before sharing logs, screenshots or project packages.

Follow the [development setup](docs/SETUP.md) and run the [checks](docs/TESTING.md) relevant to your change. Add platform-neutral behavior to the shared core and keep native file access, decoding and rendering in the platform adapters. For changes to tracing or export, explain intended output differences and compare a fixture before and after. Include the checks you ran and any platform or fixture dependencies in the pull request.

Keep private reports, artwork, derived exports and device project data outside commits. See the [fixture guide](fixtures/README.md).
