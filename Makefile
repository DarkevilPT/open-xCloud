# Convenience targets for the Blood Linux desktop client development loop.
BLOOD_DEV := blood/packaging/linux/dev.sh

.PHONY: blood-setup dev-check dev-test dev-build dev-run dev-logs dev-package dev-smoke

blood-setup:
	bash blood/packaging/linux/setup-toolchain.sh install

dev-check:
	$(BLOOD_DEV) dev-check

dev-test:
	$(BLOOD_DEV) dev-test

dev-build:
	$(BLOOD_DEV) dev-build

dev-run:
	$(BLOOD_DEV) dev-run

dev-logs:
	$(BLOOD_DEV) dev-logs

dev-package:
	$(BLOOD_DEV) dev-package

dev-smoke:
	$(BLOOD_DEV) dev-smoke
