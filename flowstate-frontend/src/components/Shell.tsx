import { NavLink, Outlet } from 'react-router'
import { api } from '../lib/api'

export function Shell() {
  const signOut = async () => {
    await api.signOut().catch(() => undefined)
    window.location.assign('/login')
  }
  return (
    <>
      <header className="topbar">
        <span className="brand">Flowstate</span>
        <nav>
          <NavLink to="/" end>Workflows</NavLink>
          <NavLink to="/templates">Templates</NavLink>
          <NavLink to="/connections">Connections</NavLink>
          <NavLink to="/runs">Runs</NavLink>
        </nav>
        <button className="quiet end" onClick={() => void signOut()}>Sign out</button>
      </header>
      <main className="page">
        <Outlet />
      </main>
    </>
  )
}
