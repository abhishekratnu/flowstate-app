import { useCallback } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { Notice, Status } from '../components/bits'
import { api } from '../lib/api'
import { time, took } from '../lib/format'
import { useLoad, usePoll } from '../lib/useLoad'

export function RunsPage() {
  const [search] = useSearchParams()
  const navigate = useNavigate()
  const chosen = Number(search.get('workflow')) || undefined
  const { data, error, reload } = useLoad(
    async () => ({ runs: await api.runs(chosen), workflows: await api.workflows() }), [chosen])
  usePoll(true, 3000, useCallback(() => reload(), [reload]))

  return (
    <>
      <div className="page-head">
        <h1>Runs</h1>
        <label className="row end">
          <span className="muted">Workflow</span>
          <select value={chosen ?? ''} onChange={(e) => void navigate(e.target.value ? `/runs?workflow=${e.target.value}` : '/runs')}>
            <option value="">All</option>
            {data?.workflows.map((w) => <option key={w.id} value={w.id}>{w.name}</option>)}
          </select>
        </label>
      </div>
      {error && <Notice>{error}</Notice>}
      {data?.runs.length === 0 && (
        <div className="empty"><h2>No runs yet</h2><p>Each event a workflow receives becomes a run, listed here.</p></div>
      )}
      {!!data?.runs.length && (
        <div className="scroll">
          <table>
            <thead><tr><th>Run</th><th>Workflow</th><th>Result</th><th>Started</th><th>Took</th></tr></thead>
            <tbody>
              {data.runs.map((run) => (
                <tr key={run.id}>
                  <td><Link to={`/runs/${run.id}`}>{run.id}</Link></td>
                  <td>{run.workflow}</td>
                  <td><Status status={run.status} /></td>
                  <td>{time(run.createdAt)}</td>
                  <td>{took(run.createdAt, run.finishedAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
          {data.runs.length === 100 && <p className="muted">Only the latest 100 are shown.</p>}
        </div>
      )}
    </>
  )
}
