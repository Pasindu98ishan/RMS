import { api, data } from './client'
import type { PrintJob, PrintJobStatus } from './types'

/** Print queue operations used by the POS and admin (M1.3). The agent's own operations are not here. */
export const printingApi = {
  testPrint(terminalId: string) {
    return data<PrintJob>(
      api.POST('/terminals/{terminalId}/test-print', { params: { path: { terminalId } } }),
    )
  },
  list(query: { status?: PrintJobStatus; terminalId?: string; size?: number } = {}) {
    return data<PrintJob[]>(api.GET('/print-jobs', { params: { query } }))
  },
  get(jobId: string) {
    return data<PrintJob>(api.GET('/print-jobs/{jobId}', { params: { path: { jobId } } }))
  },
  retry(jobId: string) {
    return data<PrintJob>(api.POST('/print-jobs/{jobId}/retry', { params: { path: { jobId } } }))
  },
}
