import '@fontsource-variable/instrument-sans'
import '@fontsource/ibm-plex-mono/400.css'
import '@xyflow/react/dist/style.css'
import './styles.css'

import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { createBrowserRouter, RouterProvider } from 'react-router'
import { Shell } from './components/Shell'
import { ConnectionsPage } from './pages/ConnectionsPage'
import { EditorPage } from './pages/EditorPage'
import { RunPage } from './pages/RunPage'
import { RunsPage } from './pages/RunsPage'
import { TemplatesPage } from './pages/TemplatesPage'
import { WorkflowsPage } from './pages/WorkflowsPage'

const router = createBrowserRouter([
  {
    element: <Shell />,
    children: [
      { path: '/', element: <WorkflowsPage /> },
      { path: '/runs', element: <RunsPage /> },
      { path: '/templates', element: <TemplatesPage /> },
      { path: '/connections', element: <ConnectionsPage /> },
    ],
  },
  { path: '/workflows/:id', element: <EditorPage /> },
  { path: '/runs/:id', element: <RunPage /> },
  { path: '*', element: <p className="page">There is nothing at this address.</p> },
])

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <RouterProvider router={router} />
  </StrictMode>,
)
