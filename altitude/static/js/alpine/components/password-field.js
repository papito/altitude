const GENERATED_LENGTH = 20

const ALPHABET = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

export function passwordField() {
    return {
        shown: false,

        inputType() {
            return this.shown ? "text" : "password"
        },

        showLabel() {
            return this.shown ? "Hide" : "Show"
        },

        toggleShown() {
            this.shown = !this.shown
        },

        generate() {
            const limit = 256 - (256 % ALPHABET.length)
            let password = ""
            while (password.length < GENERATED_LENGTH) {
                for (const byte of crypto.getRandomValues(
                    new Uint8Array(GENERATED_LENGTH),
                )) {
                    if (byte < limit && password.length < GENERATED_LENGTH) {
                        password += ALPHABET[byte % ALPHABET.length]
                    }
                }
            }
            this.$refs.input.value = password
            if (this.$refs.repeat) this.$refs.repeat.value = password
            this.shown = true
            this.$refs.input.focus()
        },
    }
}
