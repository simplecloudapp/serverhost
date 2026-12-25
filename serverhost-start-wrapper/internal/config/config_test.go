package config

import "testing"

func TestNetworkSecretComesFromTheEnvironmentWithoutTheFlag(t *testing.T) {
	t.Setenv(NetworkSecretVariable, "from-environment")

	secret := networkSecretOrEnvironment("")

	if secret != "from-environment" {
		t.Fatalf("secret = %q, want the environment's", secret)
	}
}

func TestNetworkSecretFlagWinsOverTheEnvironment(t *testing.T) {
	t.Setenv(NetworkSecretVariable, "from-environment")

	secret := networkSecretOrEnvironment("from-flag")

	if secret != "from-flag" {
		t.Fatalf("secret = %q, want the flag's", secret)
	}
}
