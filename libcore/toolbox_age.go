package libcore

import (
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"os"
	"runtime/debug"
	"strings"
	"sync"

	"filippo.io/age"
	"filippo.io/age/armor"
)

var (
	errAgeNotEncrypted = errors.New("input is not age encrypted")
	errAgeNoKeys       = errors.New("no valid age key or passphrase provided")
	ageMemoryLock      sync.Mutex
)

type AgeKeyPairResult struct {
	Public string `json:"public"`
	Secret string `json:"secret"`
	Error  string `json:"error"`
}

type AgeCryptParams struct {
	Mode       string   `json:"mode"`
	Data       string   `json:"data"`
	Keys       []string `json:"keys"`
	Passphrase string   `json:"passphrase"`
	Armor      *bool    `json:"armor,omitempty"`
}

type AgeCryptResult struct {
	Data  string `json:"data"`
	Error string `json:"error"`
}

type AgeFileCryptParams struct {
	Mode       string   `json:"mode"`
	InputPath  string   `json:"inputPath"`
	OutputPath string   `json:"outputPath"`
	Keys       []string `json:"keys"`
	Passphrase string   `json:"passphrase"`
	Armor      bool     `json:"armor"`
}

type AgeFileCryptResult struct {
	Bytes int64  `json:"bytes"`
	Error string `json:"error"`
}

// AgeGenerateKey creates a new X25519 Age public/secret key pair.
func AgeGenerateKey() string {
	id, err := age.GenerateX25519Identity()
	res := AgeKeyPairResult{}
	if err != nil {
		res.Error = err.Error()
	} else {
		res.Public = id.Recipient().String()
		res.Secret = id.String()
	}
	encoded, _ := json.Marshal(res)
	return string(encoded)
}

func buildAgeRecipients(keys []string, passphrase string) ([]age.Recipient, error) {
	recipients := make([]age.Recipient, 0, len(keys)+1)
	for _, raw := range keys {
		k := strings.TrimSpace(raw)
		if k == "" {
			continue
		}
		if strings.HasPrefix(k, "age1") {
			r, err := age.ParseX25519Recipient(k)
			if err != nil {
				return nil, err
			}
			recipients = append(recipients, r)
		} else if strings.HasPrefix(k, "AGE-SECRET-KEY-1") {
			id, err := age.ParseX25519Identity(k)
			if err != nil {
				return nil, err
			}
			recipients = append(recipients, id.Recipient())
		} else {
			parsed, err := age.ParseRecipients(strings.NewReader(k))
			if err != nil {
				return nil, err
			}
			recipients = append(recipients, parsed...)
		}
	}
	if passphrase != "" {
		r, err := age.NewScryptRecipient(passphrase)
		if err != nil {
			return nil, err
		}
		recipients = append(recipients, r)
	}
	if len(recipients) == 0 {
		return nil, errAgeNoKeys
	}
	return recipients, nil
}

func buildAgeIdentities(keys []string, passphrase string) ([]age.Identity, error) {
	identities := make([]age.Identity, 0, len(keys)+1)
	for _, raw := range keys {
		for _, line := range strings.Split(raw, "\n") {
			k := strings.TrimSpace(line)
			if k == "" || strings.HasPrefix(k, "#") {
				continue
			}
			id, err := age.ParseX25519Identity(k)
			if err != nil {
				return nil, err
			}
			identities = append(identities, id)
		}
	}
	if passphrase != "" {
		id, err := age.NewScryptIdentity(passphrase)
		if err != nil {
			return nil, err
		}
		identities = append(identities, id)
	}
	if len(identities) == 0 {
		return nil, errAgeNoKeys
	}
	return identities, nil
}

func ageEncryptStream(dst io.Writer, src io.Reader, keys []string, passphrase string, useArmor bool) (int64, error) {
	recipients, err := buildAgeRecipients(keys, passphrase)
	if err != nil {
		return 0, err
	}
	out := dst
	var armorWC io.WriteCloser
	if useArmor {
		armorWC = armor.NewWriter(dst)
		out = armorWC
	}
	encWC, err := age.Encrypt(out, recipients...)
	if err != nil {
		if armorWC != nil {
			_ = armorWC.Close()
		}
		return 0, err
	}
	n, err := io.Copy(encWC, src)
	if err != nil {
		_ = encWC.Close()
		if armorWC != nil {
			_ = armorWC.Close()
		}
		return 0, err
	}
	if err := encWC.Close(); err != nil {
		if armorWC != nil {
			_ = armorWC.Close()
		}
		return 0, err
	}
	if armorWC != nil {
		if err := armorWC.Close(); err != nil {
			return 0, err
		}
	}
	return n, nil
}

func ageDecryptStream(dst io.Writer, src io.Reader, keys []string, passphrase string) (int64, error) {
	identities, err := buildAgeIdentities(keys, passphrase)
	if err != nil {
		return 0, err
	}
	head := make([]byte, len(armor.Header))
	nHead, readErr := io.ReadFull(src, head)
	if readErr != nil && !errors.Is(readErr, io.ErrUnexpectedEOF) && !errors.Is(readErr, io.EOF) {
		return 0, readErr
	}
	combined := io.MultiReader(bytes.NewReader(head[:nHead]), src)
	var ageReader io.Reader = combined
	if strings.HasPrefix(strings.TrimSpace(string(head[:nHead])), "-----BEGIN AGE ENCRYPTED FILE-----") {
		ageReader = armor.NewReader(combined)
	}
	ageMemoryLock.Lock()
	decReader, err := age.Decrypt(ageReader, identities...)
	ageMemoryLock.Unlock()
	if err != nil {
		return 0, err
	}
	return io.Copy(dst, decReader)
}

// AgeCrypt encrypts or decrypts UTF-8 text using Age X25519 keys or passphrases.
func AgeCrypt(paramsJson string) string {
	var params AgeCryptParams
	_ = json.Unmarshal([]byte(paramsJson), &params)

	useArmor := true
	if params.Armor != nil {
		useArmor = *params.Armor
	}

	result := AgeCryptResult{}
	var outBuf bytes.Buffer
	var err error

	if params.Mode == "encrypt" {
		_, err = ageEncryptStream(&outBuf, strings.NewReader(params.Data), params.Keys, params.Passphrase, useArmor)
	} else {
		trimmed := strings.TrimSpace(params.Data)
		if !strings.HasPrefix(trimmed, "-----BEGIN AGE ENCRYPTED FILE-----") && !strings.HasPrefix(trimmed, "age-encryption.org/") {
			err = errAgeNotEncrypted
		} else {
			_, err = ageDecryptStream(&outBuf, strings.NewReader(trimmed), params.Keys, params.Passphrase)
		}
	}

	if err != nil {
		result.Error = err.Error()
	} else {
		result.Data = outBuf.String()
	}
	if len(params.Data) > 1<<20 {
		debug.FreeOSMemory()
	}
	encoded, _ := json.Marshal(result)
	return string(encoded)
}

// AgeCryptFile streams encryption or decryption directly on filesystem paths.
func AgeCryptFile(paramsJson string) string {
	var params AgeFileCryptParams
	_ = json.Unmarshal([]byte(paramsJson), &params)

	res := AgeFileCryptResult{}
	inFile, err := os.Open(params.InputPath)
	if err != nil {
		res.Error = err.Error()
		encoded, _ := json.Marshal(res)
		return string(encoded)
	}
	defer inFile.Close()

	outFile, err := os.Create(params.OutputPath)
	if err != nil {
		res.Error = err.Error()
		encoded, _ := json.Marshal(res)
		return string(encoded)
	}

	var written int64
	if params.Mode == "encrypt" {
		written, err = ageEncryptStream(outFile, inFile, params.Keys, params.Passphrase, params.Armor)
	} else {
		written, err = ageDecryptStream(outFile, inFile, params.Keys, params.Passphrase)
	}
	closeErr := outFile.Close()
	if err != nil {
		_ = os.Remove(params.OutputPath)
		res.Error = err.Error()
	} else if closeErr != nil {
		_ = os.Remove(params.OutputPath)
		res.Error = closeErr.Error()
	} else {
		res.Bytes = written
	}
	debug.FreeOSMemory()
	encoded, _ := json.Marshal(res)
	return string(encoded)
}
