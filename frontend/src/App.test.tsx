import React from 'react';
import { render, screen } from '@testing-library/react';
import App from './App';

// Stub axios so importing src/services/api.ts makes no network calls.
jest.mock('axios', () => {
  const instance = {
    get: jest.fn().mockResolvedValue({ data: [] }),
    post: jest.fn().mockResolvedValue({ data: {} }),
    put: jest.fn().mockResolvedValue({ data: {} }),
    delete: jest.fn().mockResolvedValue({ data: {} }),
    interceptors: {
      request: { use: jest.fn() },
      response: { use: jest.fn() },
    },
  };
  return { __esModule: true, default: { create: jest.fn(() => instance) }, AxiosError: class {} };
});

test('renders the app shell', async () => {
  render(<App />);
  expect((await screen.findAllByText(/survey application/i)).length).toBeGreaterThan(0);
});
