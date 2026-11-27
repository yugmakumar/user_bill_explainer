import { useEffect, useState } from 'react'

export default function Login() {
  const [csrf, setCsrf] = useState(null)
  const [loadFailed, setLoadFailed] = useState(false)
  const invalidCredentials = new URLSearchParams(window.location.search).has('error')

  useEffect(() => {
    const controller = new AbortController()
    async function loadToken() {
      try {
        const response = await fetch('/api/csrf', { signal: controller.signal })
        if (!response.ok) throw new Error('Could not load sign-in form')
        const token = await response.json()
        if (!controller.signal.aborted) setCsrf(token)
      } catch {
        if (!controller.signal.aborted) setLoadFailed(true)
      }
    }
    loadToken()
    return () => controller.abort()
  }, [])

  return (
    <main className="login-page">
      <form className="card login-form" action="/api/login" method="post">
        <h1>Sign in to billing</h1>
        {invalidCredentials && <p role="alert">Invalid email or password.</p>}
        <label htmlFor="email">Email</label>
        <input id="email" name="username" type="email" autoComplete="username" required />
        <label htmlFor="password">Password</label>
        <input id="password" name="password" type="password" autoComplete="current-password" required />
        {csrf && <input type="hidden" name={csrf.parameterName} value={csrf.token} />}
        {loadFailed && <p role="alert">Could not load the sign-in form. <a href="/login">Try again</a></p>}
        <button className="action primary" type="submit" disabled={!csrf}>Sign in</button>
      </form>
    </main>
  )
}
