const utf8 = new TextEncoder()

export function validateAccountForm(values, register, emailMismatch) {
  const errors = {}
  if (!values.email) errors.email = 'Enter your email address.'
  else if (emailMismatch || values.email.length > 254) errors.email = 'Enter a valid email address.'

  if (!values.password.trim()) errors.password = 'Enter your password.'
  else if (register && values.password.length < 12) errors.password = 'Use at least 12 characters.'
  else if (utf8.encode(values.password).length > 72) errors.password = 'Use a password of at most 72 UTF-8 bytes.'

  if (register) {
    if (!values.displayName) errors.displayName = 'Enter your display name.'
    else if (values.displayName.length > 150) errors.displayName = 'Use 150 characters or fewer.'
    if (!values.confirmPassword) errors.confirmPassword = 'Confirm your password.'
    else if (values.password !== values.confirmPassword) errors.confirmPassword = 'Passwords do not match.'
  }

  return errors
}
