import http from 'k6/http';
import { check } from 'k6';
import { Trend } from 'k6/metrics';

const sqlQueryCount = new Trend('sql_query_count');

export const options = {
  vus: Number(__ENV.VUS || 10),
  duration: __ENV.DURATION || '10s',
  thresholds: {
    http_req_failed: ['rate<0.01'],
  },
};

function readQueryCountHeader(headers) {
  return (
    headers['X-SQL-Query-Count'] ??
    headers['X-Sql-Query-Count'] ??
    headers['x-sql-query-count']
  );
}

export default function () {
  const res = http.get(__ENV.TARGET_URL);
  const queryHeader = readQueryCountHeader(res.headers);

  check(res, {
    'status is 200': (r) => r.status === 200,
    'has X-SQL-Query-Count header': () =>
      queryHeader !== undefined && Number(queryHeader) > 0,
  });

  if (queryHeader !== undefined) {
    sqlQueryCount.add(Number(queryHeader));
  }
}
