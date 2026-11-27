import Dashboard from './pages/Dashboard.jsx'

import Login from './pages/Login.jsx'

function App() {
  return window.location.pathname === '/login' ? <Login /> : <Dashboard />
}

export default App
